package com.gtceu.calcboard.api.layout;

import com.gtceu.calcboard.api.history.BoardCommand;
import com.gtceu.calcboard.api.model.CanvasGroupFrame;
import com.gtceu.calcboard.api.model.CanvasStickyNote;
import com.gtceu.calcboard.api.model.FlowGraph;
import com.gtceu.calcboard.api.model.PoolViewMode;
import com.gtceu.calcboard.api.model.RecipeNode;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.ToDoubleFunction;

/**
 * Auto align: arranges a page in a left-to-right flow on the grid.
 * <p>
 * Nodes (cards, junctions, pins, modules) are placed in columns that follow the wires, producers
 * on the left and consumers to the right. The nodes inside an expanded frame are laid out as one
 * block, the frame is fitted around them and the block takes part in the surrounding flow like a
 * single card. Folded and embedded frames move as one unit together with their hidden nodes.
 * Sticky notes and frames without nodes stay where they are and only move to the nearest grid point.
 * <p>
 * The result depends only on the wires, the sizes and the current order of the elements, so
 * running it again on an already aligned page changes nothing.
 */
public final class AutoAlignLayout {

    /** Free space between two columns, for the wires. */
    public static final double COLUMN_GAP = 64.0;
    /** Free space between two elements in the same column. */
    public static final double ROW_GAP = 24.0;
    /** Free space between two unconnected groups of elements. */
    public static final double COMPONENT_GAP = 48.0;

    private static final int MAX_ORDER_SWEEPS = 24;
    private static final double EPS = 1e-6;

    private AutoAlignLayout() {}

    /** Aligns the graph using the stored card heights. */
    public static BoardCommand apply(FlowGraph graph, int gridSize) {
        return apply(graph, gridSize, AutoAlignLayout::defaultHeight);
    }

    /**
     * Aligns the graph and returns the command that undoes and redoes the change,
     * or {@code null} when everything is already in place.
     *
     * @param heightOf the drawn height of a node; cards with automatic height only know it in the interface
     */
    public static BoardCommand apply(FlowGraph graph, int gridSize, ToDoubleFunction<RecipeNode> heightOf) {
        if (graph == null) return null;
        Run run = new Run(graph, Math.max(1, gridSize), heightOf != null ? heightOf : AutoAlignLayout::defaultHeight);
        return run.execute();
    }

    private static double defaultHeight(RecipeNode node) {
        if (node.getCardHeight() > 0) return node.getCardHeight();
        return node.isReroute() ? 32 : 160;
    }

    /** A node, a frame that moves as one unit, or an expanded frame with the elements inside it. */
    private static final class Item {
        final String key;
        RecipeNode node;
        CanvasGroupFrame frame;
        /** Null for a node or a frame that moves as one unit. */
        List<Item> children;
        final Set<String> coveredNodeIds = new LinkedHashSet<>();
        double curX, curY;
        double w, h;
        /** Position relative to the group this item is laid out in. */
        double x, y;
        double padLeft, padTop;
        int layer;
        final Set<Item> succ = new LinkedHashSet<>();
        final Set<Item> pred = new LinkedHashSet<>();
        final Set<Item> dagSucc = new LinkedHashSet<>();
        final Set<Item> dagPred = new LinkedHashSet<>();

        Item(String key) {
            this.key = key;
        }
    }

    private static final Comparator<Item> BY_KEY = Comparator.comparing(i -> i.key);
    private static final Comparator<Item> BY_CURRENT_ROW = Comparator.<Item>comparingDouble(i -> i.curY)
            .thenComparingDouble(i -> i.curX).thenComparing(BY_KEY);
    private static final Comparator<Item> BY_CURRENT_COLUMN = Comparator.<Item>comparingDouble(i -> i.curX)
            .thenComparingDouble(i -> i.curY).thenComparing(BY_KEY);

    private static final class Run {
        private final FlowGraph graph;
        private final int grid;
        private final ToDoubleFunction<RecipeNode> heightOf;

        private final Map<String, double[]> nodeTargets = new LinkedHashMap<>();
        private final Map<String, double[]> noteTargets = new LinkedHashMap<>();
        private final Map<String, double[]> frameTargets = new LinkedHashMap<>();
        /** Expanded frames that are fitted around their content: x, y, width, height. */
        private final Map<String, double[]> frameRects = new LinkedHashMap<>();

        Run(FlowGraph graph, int grid, ToDoubleFunction<RecipeNode> heightOf) {
            this.graph = graph;
            this.grid = grid;
            this.heightOf = heightOf;
        }

        private double ceil(double v) {
            return Math.ceil(v / grid - 1e-9) * grid;
        }

        private double floor(double v) {
            return Math.floor(v / grid + 1e-9) * grid;
        }

        private double round(double v) {
            return Math.round(v / grid) * (double) grid;
        }

        BoardCommand execute() {
            List<Item> roots = buildTree();
            if (!roots.isEmpty()) {
                double originX = Double.MAX_VALUE;
                double originY = Double.MAX_VALUE;
                for (Item item : roots) {
                    originX = Math.min(originX, item.curX);
                    originY = Math.min(originY, item.curY);
                }
                layoutGroup(roots);
                for (Item item : roots) {
                    place(item, round(originX) + item.x, round(originY) + item.y);
                }
            }
            for (CanvasStickyNote note : graph.getStickyNotes()) {
                noteTargets.put(note.getId(), new double[]{round(note.getPosX()), round(note.getPosY())});
            }
            return applyTargets();
        }

        // ---------------------------------------------------------------- tree

        private static boolean isUnit(CanvasGroupFrame frame) {
            PoolViewMode mode = frame.getViewMode();
            return mode == PoolViewMode.FOLDED_CARD || mode == PoolViewMode.EMBEDDED_PANEL;
        }

        private static double area(CanvasGroupFrame frame) {
            return frame.getWidth() * frame.getHeight();
        }

        /** True when {@code outer} is the larger of the two frames; the id breaks ties so no cycle can form. */
        private static boolean isLarger(CanvasGroupFrame outer, CanvasGroupFrame inner) {
            double a = area(outer);
            double b = area(inner);
            if (a != b) return a > b;
            return outer.getId().compareTo(inner.getId()) > 0;
        }

        private List<Item> buildTree() {
            List<CanvasGroupFrame> frames = new ArrayList<>();
            for (CanvasGroupFrame frame : graph.getFrames()) {
                if (frame != null) frames.add(frame);
            }

            // Each node belongs to the frame that hides it, otherwise to the smallest frame around it
            Map<String, CanvasGroupFrame> ownerOfNode = new HashMap<>();
            for (CanvasGroupFrame frame : frames) {
                if (!isUnit(frame)) continue;
                for (RecipeNode n : frame.getEnclosedNodes(graph)) {
                    ownerOfNode.putIfAbsent(n.getId(), frame);
                }
            }
            for (CanvasGroupFrame frame : frames) {
                if (isUnit(frame)) continue;
                for (RecipeNode n : frame.getEnclosedNodes(graph)) {
                    CanvasGroupFrame owner = ownerOfNode.get(n.getId());
                    if (owner == null || (!isUnit(owner) && isLarger(owner, frame))) {
                        ownerOfNode.put(n.getId(), frame);
                    }
                }
            }

            Map<String, CanvasGroupFrame> parentOfFrame = new HashMap<>();
            for (CanvasGroupFrame frame : frames) {
                double cx = frame.getPosX() + frame.getWidth() / 2.0;
                double cy = frame.getPosY() + frame.getHeight() / 2.0;
                CanvasGroupFrame parent = null;
                for (CanvasGroupFrame other : frames) {
                    if (other == frame || isUnit(other) || !other.isPointInside(cx, cy) || !isLarger(other, frame)) continue;
                    if (parent == null || isLarger(parent, other)) parent = other;
                }
                if (parent != null) parentOfFrame.put(frame.getId(), parent);
            }

            Map<String, Item> frameItems = new LinkedHashMap<>();
            for (CanvasGroupFrame frame : frames) {
                Item item = new Item("f:" + frame.getId());
                item.frame = frame;
                item.curX = frame.getPosX();
                item.curY = frame.getPosY();
                if (!isUnit(frame)) item.children = new ArrayList<>();
                frameItems.put(frame.getId(), item);
            }

            List<Item> roots = new ArrayList<>();
            for (RecipeNode node : graph.getNodes()) {
                if (node == null) continue;
                CanvasGroupFrame owner = ownerOfNode.get(node.getId());
                if (owner != null && isUnit(owner)) {
                    frameItems.get(owner.getId()).coveredNodeIds.add(node.getId());
                    continue;
                }
                Item item = new Item("n:" + node.getId());
                item.node = node;
                item.curX = node.getPosX();
                item.curY = node.getPosY();
                item.w = ceil(node.getCardWidth() > 0 ? node.getCardWidth() : (node.isReroute() ? 32 : 180));
                item.h = ceil(Math.max(1.0, heightOf.applyAsDouble(node)));
                item.coveredNodeIds.add(node.getId());
                if (owner != null) frameItems.get(owner.getId()).children.add(item);
                else roots.add(item);
            }
            for (CanvasGroupFrame frame : frames) {
                Item item = frameItems.get(frame.getId());
                CanvasGroupFrame parent = parentOfFrame.get(frame.getId());
                if (parent != null) frameItems.get(parent.getId()).children.add(item);
                else roots.add(item);
            }

            List<Item> kept = new ArrayList<>();
            for (Item item : roots) {
                if (prune(item)) kept.add(item);
            }
            return kept;
        }

        /**
         * Drops expanded frames without nodes from the layout; they are only moved onto the grid.
         * Returns false when the item itself was dropped.
         */
        private boolean prune(Item item) {
            if (item.children == null) return true;
            List<Item> kept = new ArrayList<>();
            for (Item child : item.children) {
                if (prune(child)) {
                    kept.add(child);
                    item.coveredNodeIds.addAll(child.coveredNodeIds);
                }
            }
            item.children = kept;
            if (kept.isEmpty()) {
                frameTargets.put(item.frame.getId(), new double[]{round(item.frame.getPosX()), round(item.frame.getPosY())});
                return false;
            }
            return true;
        }

        // -------------------------------------------------------------- layout

        /** Sets the size of an item, laying out the content of an expanded frame first. */
        private void measure(Item item) {
            if (item.node != null) return;
            CanvasGroupFrame frame = item.frame;
            if (item.children == null) {
                item.w = ceil(frame.getWidth());
                item.h = ceil(frame.getHeight());
                return;
            }
            double[] inner = layoutGroup(item.children);
            item.padLeft = ceil(CanvasGroupFrame.DEFAULT_PADDING);
            item.padTop = ceil(CanvasGroupFrame.DEFAULT_PADDING + CanvasGroupFrame.HEADER_HEIGHT);
            double minW = frame.isSharedMachineFrame() ? CanvasGroupFrame.MIN_SHARED_FRAME_WIDTH : CanvasGroupFrame.MIN_WIDTH;
            item.w = ceil(Math.max(minW, inner[0] + 2 * item.padLeft));
            item.h = ceil(Math.max(CanvasGroupFrame.MIN_HEIGHT, inner[1] + item.padTop + item.padLeft));
        }

        /** Places the items relative to (0, 0) and returns the width and height they take up. */
        private double[] layoutGroup(List<Item> items) {
            for (Item item : items) {
                measure(item);
                item.succ.clear();
                item.pred.clear();
                item.dagSucc.clear();
                item.dagPred.clear();
            }
            Map<String, Item> itemOfNode = new HashMap<>();
            for (Item item : items) {
                for (String id : item.coveredNodeIds) itemOfNode.put(id, item);
            }
            for (FlowGraph.ConnectionEdge edge : graph.getConnections()) {
                Item from = itemOfNode.get(edge.fromNodeId());
                Item to = itemOfNode.get(edge.toNodeId());
                if (from == null || to == null || from == to) continue;
                from.succ.add(to);
                to.pred.add(from);
            }

            List<List<Item>> components = new ArrayList<>();
            List<Item> singles = new ArrayList<>();
            Set<Item> seen = new HashSet<>();
            List<Item> sorted = new ArrayList<>(items);
            sorted.sort(BY_CURRENT_ROW);
            for (Item start : sorted) {
                if (!seen.add(start)) continue;
                List<Item> component = new ArrayList<>();
                List<Item> queue = new ArrayList<>(List.of(start));
                while (!queue.isEmpty()) {
                    Item cur = queue.remove(queue.size() - 1);
                    component.add(cur);
                    for (Item next : cur.succ) if (seen.add(next)) queue.add(next);
                    for (Item next : cur.pred) if (seen.add(next)) queue.add(next);
                }
                if (component.size() == 1) singles.add(start);
                else components.add(component);
            }

            double totalW = 0;
            double y = 0;
            for (List<Item> component : components) {
                double[] size = layoutComponent(component);
                for (Item item : component) item.y += y;
                totalW = Math.max(totalW, size[0]);
                y += size[1] + ceil(COMPONENT_GAP);
            }
            if (!singles.isEmpty()) {
                // Elements without wires go in one row below everything else
                singles.sort(BY_CURRENT_COLUMN);
                double x = 0;
                double rowH = 0;
                for (Item item : singles) {
                    item.x = x;
                    item.y = y;
                    x += item.w + ceil(ROW_GAP);
                    rowH = Math.max(rowH, item.h);
                }
                totalW = Math.max(totalW, x - ceil(ROW_GAP));
                y += rowH + ceil(COMPONENT_GAP);
            }
            return new double[]{totalW, Math.max(0, y - ceil(COMPONENT_GAP))};
        }

        private double[] layoutComponent(List<Item> component) {
            assignLayers(component);

            int layerCount = 0;
            for (Item item : component) layerCount = Math.max(layerCount, item.layer + 1);
            List<List<Item>> layers = new ArrayList<>();
            for (int i = 0; i < layerCount; i++) layers.add(new ArrayList<>());
            List<Item> sorted = new ArrayList<>(component);
            sorted.sort(BY_CURRENT_ROW);
            for (Item item : sorted) layers.get(item.layer).add(item);

            orderLayers(layers);

            double[] colH = new double[layerCount];
            double maxH = 0;
            for (int i = 0; i < layerCount; i++) {
                double h = 0;
                for (Item item : layers.get(i)) h += item.h + ceil(ROW_GAP);
                colH[i] = h - ceil(ROW_GAP);
                maxH = Math.max(maxH, colH[i]);
            }
            double x = 0;
            for (int i = 0; i < layerCount; i++) {
                double colW = 0;
                for (Item item : layers.get(i)) colW = Math.max(colW, item.w);
                double y = floor((maxH - colH[i]) / 2.0);
                for (Item item : layers.get(i)) {
                    item.x = x + floor((colW - item.w) / 2.0);
                    item.y = y;
                    y += item.h + ceil(ROW_GAP);
                }
                x += colW + ceil(COLUMN_GAP);
            }
            return new double[]{x - ceil(COLUMN_GAP), maxH};
        }

        /** Column of each item: one further right than its last producer. Wires that close a loop are ignored. */
        private void assignLayers(List<Item> component) {
            List<Item> starts = new ArrayList<>(component);
            // The order must not depend on positions, or a loop would be cut at a different wire after every run
            starts.sort(Comparator.<Item>comparingInt(i -> i.pred.isEmpty() ? 0 : 1).thenComparing(BY_KEY));
            Map<Item, Integer> state = new HashMap<>();
            List<Item> postOrder = new ArrayList<>();
            for (Item start : starts) {
                if (state.containsKey(start)) continue;
                List<Item> stack = new ArrayList<>();
                List<java.util.Iterator<Item>> iterators = new ArrayList<>();
                state.put(start, 1);
                stack.add(start);
                iterators.add(sortedByKey(start.succ).iterator());
                while (!stack.isEmpty()) {
                    Item cur = stack.get(stack.size() - 1);
                    java.util.Iterator<Item> it = iterators.get(iterators.size() - 1);
                    if (it.hasNext()) {
                        Item next = it.next();
                        Integer s = state.get(next);
                        if (s == null) {
                            cur.dagSucc.add(next);
                            next.dagPred.add(cur);
                            state.put(next, 1);
                            stack.add(next);
                            iterators.add(sortedByKey(next.succ).iterator());
                        } else if (s == 2) {
                            cur.dagSucc.add(next);
                            next.dagPred.add(cur);
                        }
                    } else {
                        state.put(cur, 2);
                        postOrder.add(cur);
                        stack.remove(stack.size() - 1);
                        iterators.remove(iterators.size() - 1);
                    }
                }
            }
            for (Item item : component) item.layer = 0;
            for (int i = postOrder.size() - 1; i >= 0; i--) {
                Item item = postOrder.get(i);
                for (Item p : item.dagPred) item.layer = Math.max(item.layer, p.layer + 1);
            }
            // A producer without inputs sits directly left of its first consumer
            for (Item item : component) {
                if (!item.dagPred.isEmpty() || item.dagSucc.isEmpty()) continue;
                int min = Integer.MAX_VALUE;
                for (Item s : item.dagSucc) min = Math.min(min, s.layer);
                item.layer = min - 1;
            }
        }

        private static List<Item> sortedByKey(Set<Item> items) {
            List<Item> list = new ArrayList<>(items);
            list.sort(BY_KEY);
            return list;
        }

        /** Reorders the items of each column towards the average row of their neighbours, to reduce wire crossings. */
        private void orderLayers(List<List<Item>> layers) {
            for (int sweep = 0; sweep < MAX_ORDER_SWEEPS; sweep++) {
                boolean changed = false;
                for (int i = 1; i < layers.size(); i++) {
                    changed |= sortByNeighbours(layers.get(i), layers.get(i - 1), true);
                }
                for (int i = layers.size() - 2; i >= 0; i--) {
                    changed |= sortByNeighbours(layers.get(i), layers.get(i + 1), false);
                }
                if (!changed) break;
            }
        }

        private boolean sortByNeighbours(List<Item> layer, List<Item> reference, boolean usePredecessors) {
            Map<Item, Integer> refIndex = new HashMap<>();
            for (int i = 0; i < reference.size(); i++) refIndex.put(reference.get(i), i);
            Map<Item, Double> weight = new HashMap<>();
            for (int i = 0; i < layer.size(); i++) {
                Item item = layer.get(i);
                double sum = 0;
                int count = 0;
                for (Item n : usePredecessors ? item.dagPred : item.dagSucc) {
                    Integer idx = refIndex.get(n);
                    if (idx != null) {
                        sum += idx;
                        count++;
                    }
                }
                weight.put(item, count > 0 ? sum / count : (double) i);
            }
            List<Item> before = new ArrayList<>(layer);
            layer.sort(Comparator.comparingDouble(weight::get));
            return !before.equals(layer);
        }

        // ------------------------------------------------------------- targets

        private void place(Item item, double absX, double absY) {
            if (item.node != null) {
                nodeTargets.put(item.node.getId(), new double[]{absX, absY});
                return;
            }
            CanvasGroupFrame frame = item.frame;
            if (item.children == null) {
                frameTargets.put(frame.getId(), new double[]{absX, absY});
                double dx = absX - frame.getPosX();
                double dy = absY - frame.getPosY();
                for (String id : item.coveredNodeIds) {
                    RecipeNode hidden = graph.findNodeById(id);
                    if (hidden != null) nodeTargets.put(id, new double[]{hidden.getPosX() + dx, hidden.getPosY() + dy});
                }
                return;
            }
            frameRects.put(frame.getId(), new double[]{absX, absY, item.w, item.h});
            for (Item child : item.children) {
                place(child, absX + item.padLeft + child.x, absY + item.padTop + child.y);
            }
        }

        private BoardCommand applyTargets() {
            Map<String, double[]> nodeDeltas = new HashMap<>();
            Map<String, double[]> noteDeltas = new HashMap<>();
            Map<String, double[]> frameDeltas = new HashMap<>();
            List<BoardCommand> commands = new ArrayList<>();

            for (Map.Entry<String, double[]> e : nodeTargets.entrySet()) {
                RecipeNode node = graph.findNodeById(e.getKey());
                if (node == null) continue;
                double dx = e.getValue()[0] - node.getPosX();
                double dy = e.getValue()[1] - node.getPosY();
                if (Math.abs(dx) < EPS && Math.abs(dy) < EPS) continue;
                nodeDeltas.put(node.getId(), new double[]{dx, dy});
                node.setPos(e.getValue()[0], e.getValue()[1]);
            }
            for (Map.Entry<String, double[]> e : noteTargets.entrySet()) {
                CanvasStickyNote note = graph.findStickyNoteById(e.getKey());
                if (note == null) continue;
                double dx = e.getValue()[0] - note.getPosX();
                double dy = e.getValue()[1] - note.getPosY();
                if (Math.abs(dx) < EPS && Math.abs(dy) < EPS) continue;
                noteDeltas.put(note.getId(), new double[]{dx, dy});
                note.setPos(e.getValue()[0], e.getValue()[1]);
            }
            for (Map.Entry<String, double[]> e : frameTargets.entrySet()) {
                CanvasGroupFrame frame = graph.findFrameById(e.getKey());
                if (frame == null) continue;
                double dx = e.getValue()[0] - frame.getPosX();
                double dy = e.getValue()[1] - frame.getPosY();
                if (Math.abs(dx) < EPS && Math.abs(dy) < EPS) continue;
                frameDeltas.put(frame.getId(), new double[]{dx, dy});
                frame.setPos(e.getValue()[0], e.getValue()[1]);
            }
            if (!nodeDeltas.isEmpty() || !noteDeltas.isEmpty() || !frameDeltas.isEmpty()) {
                commands.add(new BoardCommand.MoveComponentsCommand(nodeDeltas, noteDeltas, frameDeltas));
            }
            for (Map.Entry<String, double[]> e : frameRects.entrySet()) {
                CanvasGroupFrame frame = graph.findFrameById(e.getKey());
                if (frame == null) continue;
                double[] r = e.getValue();
                double oldX = frame.getPosX(), oldY = frame.getPosY(), oldW = frame.getWidth(), oldH = frame.getHeight();
                if (Math.abs(r[0] - oldX) < EPS && Math.abs(r[1] - oldY) < EPS
                        && Math.abs(r[2] - oldW) < EPS && Math.abs(r[3] - oldH) < EPS) continue;
                frame.setPos(r[0], r[1]);
                frame.setWidth(r[2]);
                frame.setHeight(r[3]);
                frame.invalidateFoldedPortCache();
                commands.add(new BoardCommand.ResizeFrameCommand(frame.getId(), oldX, oldY, oldW, oldH,
                        r[0], r[1], r[2], r[3], "Auto align frame " + frame.getTitle()));
            }
            if (commands.isEmpty()) return null;
            return new BoardCommand.CompoundCommand(commands, "Auto align");
        }
    }
}
