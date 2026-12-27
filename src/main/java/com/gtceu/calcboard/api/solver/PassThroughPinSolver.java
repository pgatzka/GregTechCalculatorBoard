package com.gtceu.calcboard.api.solver;

import com.gtceu.calcboard.api.model.BoundaryPinNode;
import com.gtceu.calcboard.api.model.FlowGraph;
import com.gtceu.calcboard.api.model.RecipeNode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Handles module boundary pins that are set to follow the flow: an input pin that produces whatever
 * is asked for, and an output pin that consumes whatever is left over.
 * <p>
 * Such a pin never sets a rate of its own. Auto ratio runs as if the pin and its wires were not
 * there, and each efficiency solve resizes the pin to the flow it finds.
 */
public final class PassThroughPinSolver {

    private static final int MAX_JUNCTION_DEPTH = 32;

    private PassThroughPinSolver() {}

    public static boolean isPassThrough(RecipeNode node) {
        return node != null && node.isBoundaryPin() && node.asBoundaryPin().isPassThrough();
    }

    private static boolean isPassThroughSink(RecipeNode node) {
        return isPassThrough(node) && node.asBoundaryPin().getDirection() == BoundaryPinNode.PinDirection.OUTPUT;
    }

    private static List<BoundaryPinNode> collectPins(FlowGraph graph) {
        List<BoundaryPinNode> pins = new ArrayList<>();
        if (graph == null) return pins;
        for (RecipeNode node : graph.getNodes()) {
            if (node instanceof BoundaryPinNode pin && pin.isPassThrough()) {
                pins.add(pin);
            }
        }
        return pins;
    }

    /**
     * Takes the wires of all pass-through pins out of the graph, so that a ratio solve does not see them.
     *
     * @return the complete wire list as it was, to hand to {@link #restoreEdges}, or null if nothing was removed
     */
    public static List<FlowGraph.ConnectionEdge> detachEdges(FlowGraph graph) {
        List<BoundaryPinNode> pins = collectPins(graph);
        if (pins.isEmpty()) return null;

        Set<String> pinIds = new HashSet<>();
        for (BoundaryPinNode pin : pins) {
            pinIds.add(pin.getId());
        }
        List<FlowGraph.ConnectionEdge> original = new ArrayList<>(graph.getConnections());
        boolean removed = graph.removeConnectionIf(edge -> pinIds.contains(edge.fromNodeId()) || pinIds.contains(edge.toNodeId()));
        return removed ? original : null;
    }

    /** Puts back the wire list returned by {@link #detachEdges}, in its original order. */
    public static void restoreEdges(FlowGraph graph, List<FlowGraph.ConnectionEdge> original) {
        if (graph == null || original == null) return;
        graph.clearConnections();
        graph.addConnections(original);
    }

    /**
     * Runs before an efficiency solve. Input pins are sized to the full demand of what they feed, so they
     * never starve a machine. Output pins are set to take nothing, so they never compete with a real consumer.
     */
    public static void prepareForEfficiencySolve(FlowGraph graph) {
        List<BoundaryPinNode> pins = collectPins(graph);
        if (pins.isEmpty()) return;

        Map<String, Double> fullEfficiency = new HashMap<>();
        for (RecipeNode node : graph.getNodes()) {
            fullEfficiency.put(node.getId(), 1.0);
        }

        for (BoundaryPinNode pin : pins) {
            if (!pin.isBound()) continue;
            if (pin.getDirection() == BoundaryPinNode.PinDirection.INPUT) {
                pin.setFlowRate(computeConnectedDemand(graph, pin, fullEfficiency));
            } else {
                pin.setFlowRate(0.0);
            }
        }
    }

    private static double computeConnectedDemand(FlowGraph graph, BoundaryPinNode pin, Map<String, Double> fullEfficiency) {
        double total = 0.0;
        for (FlowGraph.ConnectionEdge edge : graph.getConnections()) {
            if (!edge.fromNodeId().equals(pin.getId()) || edge.outputIndex() != 0) continue;
            RecipeNode consumer = graph.findNodeById(edge.toNodeId());
            if (consumer == null || consumer.isBoundaryPin()) continue;
            double demand = FlowEdgeAllocator.getConnectedConsumerDemand(graph, consumer, edge.inputIndex(), fullEfficiency);
            if (edge.hasFixedLimit()) {
                demand = Math.min(demand, edge.fixedFlowLimit());
            }
            total += Math.max(0.0, demand);
        }
        return total;
    }

    /**
     * Runs after an efficiency solve, while the output pins still take nothing. Each output pin is sized to
     * what its producers have left once every real consumer is served.
     */
    public static void finishEfficiencySolve(FlowGraph graph, Map<String, Double> effMap, FlowEdgeAllocator.SolverContext context) {
        List<BoundaryPinNode> pins = collectPins(graph);
        if (pins.isEmpty()) return;

        LeftoverCalculator calculator = new LeftoverCalculator(graph, effMap, context);
        Map<BoundaryPinNode, Double> leftovers = new HashMap<>();
        for (BoundaryPinNode pin : pins) {
            if (pin.isBound() && pin.getDirection() == BoundaryPinNode.PinDirection.OUTPUT) {
                leftovers.put(pin, calculator.leftoverInto(pin));
            }
        }

        for (Map.Entry<BoundaryPinNode, Double> entry : leftovers.entrySet()) {
            entry.getKey().setFlowRate(entry.getValue());
        }
        for (BoundaryPinNode pin : pins) {
            pin.setEfficiency(1.0);
            if (effMap != null) {
                effMap.put(pin.getId(), 1.0);
            }
        }
    }

    /** Works out how much of each port's output no real consumer takes, following junctions upstream. */
    private static final class LeftoverCalculator {
        private final FlowGraph graph;
        private final Map<String, Double> effMap;
        private final FlowEdgeAllocator.SolverContext context;
        private final Map<String, Double> shareCache = new HashMap<>();
        private final Map<String, Boolean> reachCache = new HashMap<>();
        private final Set<String> inProgress = new HashSet<>();

        LeftoverCalculator(FlowGraph graph, Map<String, Double> effMap, FlowEdgeAllocator.SolverContext context) {
            this.graph = graph;
            this.effMap = effMap;
            this.context = context;
        }

        double leftoverInto(BoundaryPinNode pin) {
            double total = 0.0;
            for (FlowGraph.ConnectionEdge edge : graph.getConnections()) {
                if (!edge.toNodeId().equals(pin.getId()) || edge.inputIndex() != 0) continue;
                RecipeNode producer = graph.findNodeById(edge.fromNodeId());
                if (producer == null) continue;
                double share = freeShare(producer, producer.isReroute() ? 0 : edge.outputIndex(), 0);
                if (edge.hasFixedLimit()) {
                    share = Math.min(share, edge.fixedFlowLimit());
                }
                total += share;
            }
            return total;
        }

        /** The unclaimed output of one port, divided among the wires that lead to a pass-through output pin. */
        private double freeShare(RecipeNode producer, int outputIndex, int depth) {
            if (producer.isBoundaryPin() || producer.isVoidSink() || depth > MAX_JUNCTION_DEPTH) return 0.0;

            String key = producer.getId() + ":" + outputIndex;
            Double cached = shareCache.get(key);
            if (cached != null) return cached;
            if (!inProgress.add(key)) return 0.0;

            try {
                double claimed = 0.0;
                int freeTakers = 0;
                for (FlowGraph.ConnectionEdge edge : graph.getConnections()) {
                    if (!edge.fromNodeId().equals(producer.getId())) continue;
                    if (!producer.isReroute() && edge.outputIndex() != outputIndex) continue;
                    RecipeNode target = graph.findNodeById(edge.toNodeId());
                    if (target == null) continue;
                    if (reachesPassThroughSink(target, new HashSet<>())) {
                        freeTakers++;
                    }
                    if (!isPassThroughSink(target)) {
                        claimed += claimedBy(edge, target);
                    }
                }
                if (freeTakers == 0) {
                    shareCache.put(key, 0.0);
                    return 0.0;
                }

                double free = producer.isReroute()
                        ? junctionFreeAmount(producer, claimed, depth)
                        : FlowEdgeAllocator.getEffectiveProducerOutputRate(graph, producer, outputIndex, effMap, new HashSet<>(), context) - claimed;
                double share = Math.max(0.0, free) / freeTakers;
                shareCache.put(key, share);
                return share;
            } finally {
                inProgress.remove(key);
            }
        }

        private double junctionFreeAmount(RecipeNode junction, double claimedDownstream, int depth) {
            double upstreamFree = 0.0;
            double arriving = 0.0;
            for (FlowGraph.ConnectionEdge edge : graph.getConnections()) {
                if (!edge.toNodeId().equals(junction.getId())) continue;
                RecipeNode producer = graph.findNodeById(edge.fromNodeId());
                if (producer == null) continue;
                arriving += allocated(edge);
                double share = freeShare(producer, producer.isReroute() ? 0 : edge.outputIndex(), depth + 1);
                if (edge.hasFixedLimit()) {
                    share = Math.min(share, edge.fixedFlowLimit());
                }
                upstreamFree += share;
            }

            // The junction's own fixed supply first covers what upstream cannot deliver; the rest of it is free too.
            double external = !junction.isInfiniteSupply() && junction.isExternalSupply() ? Math.max(0.0, junction.getExternalSupplyRate()) : 0.0;
            double drained = junction.isFixedDrain() ? Math.max(0.0, junction.getExternalDrainRate()) : 0.0;
            double shortfall = Math.max(0.0, claimedDownstream + drained - arriving);
            return upstreamFree + Math.max(0.0, external - shortfall);
        }

        /** What a real consumer takes through a wire: never more than it asks for, however much is pushed at it. */
        private double claimedBy(FlowGraph.ConnectionEdge edge, RecipeNode target) {
            double demand = FlowEdgeAllocator.getConnectedConsumerDemand(graph, target, edge.inputIndex(), effMap, context);
            if (edge.hasFixedLimit()) {
                demand = Math.min(demand, edge.fixedFlowLimit());
            }
            return Math.max(0.0, Math.min(allocated(edge), demand));
        }

        private boolean reachesPassThroughSink(RecipeNode node, Set<String> visited) {
            if (isPassThroughSink(node)) return true;
            if (!node.isReroute() || node.isVoidSink()) return false;
            Boolean cached = reachCache.get(node.getId());
            if (cached != null) return cached;
            if (!visited.add(node.getId())) return false;

            boolean reaches = false;
            for (FlowGraph.ConnectionEdge edge : graph.getConnections()) {
                if (!edge.fromNodeId().equals(node.getId())) continue;
                RecipeNode target = graph.findNodeById(edge.toNodeId());
                if (target != null && reachesPassThroughSink(target, visited)) {
                    reaches = true;
                    break;
                }
            }
            reachCache.put(node.getId(), reaches);
            return reaches;
        }

        private double allocated(FlowGraph.ConnectionEdge edge) {
            return Math.max(0.0, FlowEdgeAllocator.getEdgeAllocatedFlow(graph, edge, effMap, new HashSet<>(), context));
        }
    }
}
