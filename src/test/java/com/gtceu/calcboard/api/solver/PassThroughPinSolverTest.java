package com.gtceu.calcboard.api.solver;

import com.gtceu.calcboard.api.history.command.ModifyPropertyCommand;
import com.gtceu.calcboard.api.model.BoundaryPinNode;
import com.gtceu.calcboard.api.model.FlowGraph;
import com.gtceu.calcboard.api.model.IngredientStack;
import com.gtceu.calcboard.api.model.ModuleInputPin;
import com.gtceu.calcboard.api.model.ModuleOutputPin;
import com.gtceu.calcboard.api.model.RecipeNode;
import com.gtceu.calcboard.api.type.GTVoltageTier;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

public class PassThroughPinSolverTest {

    private static IngredientStack water(double amount) {
        return IngredientStack.fluid(ResourceLocation.tryParse("minecraft:water"), "Water", amount);
    }

    private static IngredientStack steam(double amount) {
        return IngredientStack.fluid(ResourceLocation.tryParse("gtceu:steam"), "Steam", amount);
    }

    /** One cycle per second, so a stack amount is a rate per second for a single machine. */
    private static RecipeNode machine(String name, double count) {
        RecipeNode node = RecipeNode.create(name, 20.0, 0.0, GTVoltageTier.LV);
        node.setMachineCount(count);
        return node;
    }

    @Test
    public void inputPinSuppliesWhatIsAskedFor() {
        FlowGraph graph = new FlowGraph();
        ModuleInputPin pin = new ModuleInputPin(null, "Water", water(100.0));
        RecipeNode boiler = machine("Boiler", 4.0);
        boiler.getInputs().add(water(100.0));
        graph.addNode(pin);
        graph.addNode(boiler);
        graph.addConnection(pin.getId(), 0, boiler.getId(), 0);

        FlowGraphSolver.computeSummary(graph);
        Assertions.assertEquals(0.25, boiler.getEfficiency(), 0.001, "a fixed pin of 100/s starves four boilers");

        pin.setPassThrough(true);
        FlowGraphSolver.computeSummary(graph);
        Assertions.assertEquals(1.0, boiler.getEfficiency(), 0.001);
        Assertions.assertEquals(400.0, pin.getPortStack().getAmount(), 0.001);
        Assertions.assertEquals(400.0, pin.getBoundIngredient().getAmount(), 0.001);

        boiler.setMachineCount(2.0);
        FlowGraphSolver.computeSummary(graph);
        Assertions.assertEquals(200.0, pin.getPortStack().getAmount(), 0.001, "the pin follows a later change of demand");
    }

    @Test
    public void outputPinTakesWhatIsLeftOver() {
        FlowGraph graph = new FlowGraph();
        RecipeNode boiler = machine("Boiler", 1.0);
        boiler.getOutputs().add(steam(1000.0));
        RecipeNode turbine = machine("Turbine", 1.0);
        turbine.getInputs().add(steam(300.0));
        ModuleOutputPin pin = new ModuleOutputPin(null, "Steam", steam(5000.0));
        pin.setPassThrough(true);
        graph.addNode(boiler);
        graph.addNode(turbine);
        graph.addNode(pin);
        graph.addConnection(boiler.getId(), 0, turbine.getId(), 0);
        graph.addConnection(boiler.getId(), 0, pin.getId(), 0);

        FlowGraphSolver.computeSummary(graph);

        Assertions.assertEquals(1.0, turbine.getEfficiency(), 0.001, "the pin must not take steam from the turbine");
        Assertions.assertEquals(700.0, pin.getPortStack().getAmount(), 0.001);
    }

    @Test
    public void outputPinTakesWhatIsLeftOverBehindAJunction() {
        FlowGraph graph = new FlowGraph();
        RecipeNode boiler = machine("Boiler", 1.0);
        boiler.getOutputs().add(steam(1000.0));
        RecipeNode junction = RecipeNode.createReroute(0.0, 0.0);
        junction.bindRerouteIngredient(steam(1000.0));
        RecipeNode turbine = machine("Turbine", 1.0);
        turbine.getInputs().add(steam(300.0));
        ModuleOutputPin pin = new ModuleOutputPin(null, "Steam", steam(1.0));
        pin.setPassThrough(true);
        graph.addNode(boiler);
        graph.addNode(junction);
        graph.addNode(turbine);
        graph.addNode(pin);
        graph.addConnection(boiler.getId(), 0, junction.getId(), 0);
        graph.addConnection(junction.getId(), 0, turbine.getId(), 0);
        graph.addConnection(junction.getId(), 0, pin.getId(), 0);

        FlowGraphSolver.computeSummary(graph);

        Assertions.assertEquals(1.0, turbine.getEfficiency(), 0.001);
        Assertions.assertEquals(700.0, pin.getPortStack().getAmount(), 0.001);
    }

    @Test
    public void twoOutputPinsShareWhatIsLeftOver() {
        FlowGraph graph = new FlowGraph();
        RecipeNode boiler = machine("Boiler", 1.0);
        boiler.getOutputs().add(steam(1000.0));
        ModuleOutputPin first = new ModuleOutputPin(null, "Steam A", steam(1.0));
        ModuleOutputPin second = new ModuleOutputPin(null, "Steam B", steam(1.0));
        first.setPassThrough(true);
        second.setPassThrough(true);
        graph.addNode(boiler);
        graph.addNode(first);
        graph.addNode(second);
        graph.addConnection(boiler.getId(), 0, first.getId(), 0);
        graph.addConnection(boiler.getId(), 0, second.getId(), 0);

        FlowGraphSolver.computeSummary(graph);

        Assertions.assertEquals(500.0, first.getPortStack().getAmount(), 0.001);
        Assertions.assertEquals(500.0, second.getPortStack().getAmount(), 0.001);
    }

    @Test
    public void autoRatioIgnoresPassThroughPins() {
        FlowGraph graph = new FlowGraph();
        RecipeNode boiler = machine("Boiler", 1.0);
        boiler.getOutputs().add(steam(100.0));
        RecipeNode turbine = machine("Turbine", 3.0);
        turbine.getInputs().add(steam(100.0));
        ModuleOutputPin pin = new ModuleOutputPin(null, "Steam", steam(5000.0));
        graph.addNode(boiler);
        graph.addNode(turbine);
        graph.addNode(pin);
        graph.addConnection(boiler.getId(), 0, pin.getId(), 0);
        graph.addConnection(boiler.getId(), 0, turbine.getId(), 0);
        List<FlowGraph.ConnectionEdge> edgesBefore = new ArrayList<>(graph.getConnections());

        pin.setPassThrough(true);
        FlowGraphSolver.autoRatioFromAnchor(graph, turbine, false);

        Assertions.assertEquals(3.0, turbine.getMachineCount(), 0.001);
        Assertions.assertEquals(3.0, boiler.getMachineCount(), 0.001, "only the turbines size the boilers");
        Assertions.assertEquals(edgesBefore, graph.getConnections(), "the pin's wires are back, in the same order");

        FlowGraphSolver.computeSummary(graph);
        Assertions.assertEquals(0.0, pin.getPortStack().getAmount(), 0.001, "nothing is left over once the ratio is exact");
    }

    @Test
    public void autoRatioFromAPassThroughPinDoesNothing() {
        FlowGraph graph = new FlowGraph();
        ModuleInputPin pin = new ModuleInputPin(null, "Water", water(100.0));
        pin.setPassThrough(true);
        RecipeNode boiler = machine("Boiler", 4.0);
        boiler.getInputs().add(water(100.0));
        graph.addNode(pin);
        graph.addNode(boiler);
        graph.addConnection(pin.getId(), 0, boiler.getId(), 0);

        FlowGraphSolver.autoRatioFromAnchor(graph, pin, false);

        Assertions.assertEquals(4.0, boiler.getMachineCount(), 0.001);
        Assertions.assertEquals(1, graph.getConnections().size());
    }

    @Test
    public void unboundPinBindsToAResource() {
        ModuleInputPin pin = new ModuleInputPin(null, null, null);
        Assertions.assertFalse(pin.isBound());
        Assertions.assertEquals(BoundaryPinNode.DEFAULT_INPUT_LABEL, pin.getName());

        pin.bindIngredient(water(250.0), 750.0);

        Assertions.assertTrue(pin.isBound());
        Assertions.assertEquals(1, pin.getOutputs().size());
        Assertions.assertEquals(750.0, pin.getOutputs().get(0).getAmount(), 0.001);
        Assertions.assertEquals(750.0, pin.getBoundIngredient().getAmount(), 0.001);
        Assertions.assertEquals("Water", pin.getName(), "a pin with the default label is named after its resource");
    }

    @Test
    public void unboundPinIsNoPortOfTheModule() {
        FlowGraph subGraph = new FlowGraph();
        ModuleInputPin bound = new ModuleInputPin(null, "Water", water(100.0));
        subGraph.addNode(bound);
        subGraph.addNode(new ModuleInputPin(null, null, null));
        subGraph.addNode(new ModuleOutputPin(null, null, null));
        RecipeNode moduleNode = RecipeNode.create("Module", 20.0, 1.0, GTVoltageTier.LV);
        moduleNode.setModule(true);

        FlowGraphModuleHandler.syncModulePortsFromSubGraph(moduleNode, subGraph);

        Assertions.assertEquals(1, moduleNode.getInputs().size());
        Assertions.assertEquals(List.of(bound.getId()), moduleNode.getInputPinNodeIds());
        Assertions.assertTrue(moduleNode.getOutputs().isEmpty());
    }

    @Test
    public void passThroughSurvivesSaveCopyAndUndo() {
        ModuleOutputPin pin = new ModuleOutputPin(null, "Steam", steam(100.0));
        pin.setPassThrough(true);

        RecipeNode loaded = RecipeNode.deserializeNBT(pin.serializeNBT());
        Assertions.assertTrue(loaded.isBoundaryPin());
        Assertions.assertTrue(loaded.asBoundaryPin().isPassThrough());

        RecipeNode copy = pin.copy();
        Assertions.assertTrue(copy.asBoundaryPin().isPassThrough());

        ModuleOutputPin plain = new ModuleOutputPin(null, "Steam", steam(100.0));
        Assertions.assertFalse(RecipeNode.deserializeNBT(plain.serializeNBT()).asBoundaryPin().isPassThrough());

        FlowGraph graph = new FlowGraph();
        graph.addNode(pin);
        ModifyPropertyCommand<Boolean> command = ModifyPropertyCommand.pinPassThrough(pin.getId(), true, false);
        command.redo(graph);
        Assertions.assertFalse(pin.isPassThrough());
        command.undo(graph);
        Assertions.assertTrue(pin.isPassThrough());
    }
}
