package com.gtceu.calcboard.api.layout;

import com.gtceu.calcboard.api.history.BoardCommand;
import com.gtceu.calcboard.api.model.CanvasGroupFrame;
import com.gtceu.calcboard.api.model.CanvasStickyNote;
import com.gtceu.calcboard.api.model.FlowGraph;
import com.gtceu.calcboard.api.model.RecipeNode;
import com.gtceu.calcboard.api.storage.BoardManager;
import com.gtceu.calcboard.api.type.GTVoltageTier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;

public class AutoAlignLayoutTest {

    @BeforeEach
    public void setUp() {
        BoardManager.getInstance().resetToDefault();
    }

    @AfterEach
    public void tearDown() {
        BoardManager.getInstance().resetToDefault();
    }

    private static RecipeNode node(FlowGraph graph, String name, double x, double y) {
        RecipeNode n = RecipeNode.create(name, 20.0, 30.0, GTVoltageTier.LV);
        n.setPos(x, y);
        n.setCardHeight(100);
        graph.addNode(n);
        return n;
    }

    private static void assertOnGrid(double value, int gridSize, String what) {
        Assertions.assertEquals(0.0, Math.abs(value) % gridSize, 1e-9, what + " = " + value + " at grid " + gridSize);
    }

    private static boolean overlap(RecipeNode a, RecipeNode b) {
        return a.getPosX() < b.getPosX() + b.getCardWidth() && b.getPosX() < a.getPosX() + a.getCardWidth()
                && a.getPosY() < b.getPosY() + b.getCardHeight() && b.getPosY() < a.getPosY() + a.getCardHeight();
    }

    @Test
    public void testChainFlowsLeftToRightOnTheGrid() {
        for (int gridSize : new int[]{4, 8, 16, 32}) {
            BoardManager.getInstance().setGridSnapSize(gridSize);
            FlowGraph graph = new FlowGraph();
            // Placed right to left and off the grid on purpose
            RecipeNode a = node(graph, "A", 903.3, 211.7);
            RecipeNode b = node(graph, "B", 401.2, 57.1);
            RecipeNode c = node(graph, "C", 13.9, 300.4);
            RecipeNode junction = RecipeNode.createReroute(77.7, 9.1);
            graph.addNode(junction);
            graph.addConnection(a.getId(), 0, b.getId(), 0);
            graph.addConnection(b.getId(), 0, junction.getId(), 0);
            graph.addConnection(junction.getId(), 0, c.getId(), 0);

            Assertions.assertNotNull(AutoAlignLayout.apply(graph, gridSize));

            Assertions.assertTrue(a.getPosX() + a.getCardWidth() < b.getPosX(), "A left of B");
            Assertions.assertTrue(b.getPosX() + b.getCardWidth() < junction.getPosX(), "B left of junction");
            Assertions.assertTrue(junction.getPosX() + junction.getCardWidth() < c.getPosX(), "junction left of C");
            for (RecipeNode n : graph.getNodes()) {
                assertOnGrid(n.getPosX(), gridSize, "x");
                assertOnGrid(n.getPosY(), gridSize, "y");
            }
        }
    }

    @Test
    public void testSecondRunChangesNothing() {
        FlowGraph graph = new FlowGraph();
        RecipeNode a = node(graph, "A", 500, 400);
        RecipeNode b = node(graph, "B", 300, 100);
        RecipeNode c = node(graph, "C", 100, 250);
        RecipeNode d = node(graph, "D", 0, 0);
        RecipeNode lonely = node(graph, "Lonely", 40, 900);
        graph.addConnection(a.getId(), 0, c.getId(), 0);
        graph.addConnection(b.getId(), 0, c.getId(), 1);
        graph.addConnection(c.getId(), 0, d.getId(), 0);
        // A loop back from D to A must not break the layering
        graph.addConnection(d.getId(), 0, a.getId(), 0);

        Assertions.assertNotNull(AutoAlignLayout.apply(graph, 16));
        Assertions.assertNull(AutoAlignLayout.apply(graph, 16), "an aligned page must stay as it is");

        List<RecipeNode> nodes = graph.getNodes();
        for (int i = 0; i < nodes.size(); i++) {
            for (int j = i + 1; j < nodes.size(); j++) {
                Assertions.assertFalse(overlap(nodes.get(i), nodes.get(j)),
                        nodes.get(i).getName() + " overlaps " + nodes.get(j).getName());
            }
        }
        Assertions.assertTrue(lonely.getPosY() > Math.max(a.getPosY(), b.getPosY()), "unwired card goes below the flow");
    }

    @Test
    public void testUndoRestoresOriginalPositions() {
        FlowGraph graph = new FlowGraph();
        RecipeNode a = node(graph, "A", 333.3, 77.7);
        RecipeNode b = node(graph, "B", 12.5, 400.25);
        graph.addConnection(a.getId(), 0, b.getId(), 0);
        CanvasStickyNote note = CanvasStickyNote.create("Note", "text", 0, 1001.0, 503.0);
        graph.addStickyNote(note);

        BoardCommand cmd = AutoAlignLayout.apply(graph, 16);
        Assertions.assertNotNull(cmd);
        double alignedAx = a.getPosX();

        // The note has no wires: it only moves to the nearest grid point
        Assertions.assertEquals(1008.0, note.getPosX(), 1e-9);
        Assertions.assertEquals(496.0, note.getPosY(), 1e-9);

        cmd.undo(graph);
        Assertions.assertEquals(333.3, a.getPosX(), 1e-6);
        Assertions.assertEquals(77.7, a.getPosY(), 1e-6);
        Assertions.assertEquals(12.5, b.getPosX(), 1e-6);
        Assertions.assertEquals(400.25, b.getPosY(), 1e-6);
        Assertions.assertEquals(1001.0, note.getPosX(), 1e-6);

        cmd.redo(graph);
        Assertions.assertEquals(alignedAx, a.getPosX(), 1e-6);
    }

    @Test
    public void testFrameStaysAroundItsCardsAndActsAsOneBlock() {
        FlowGraph graph = new FlowGraph();
        RecipeNode source = node(graph, "Source", 2000, 0);
        RecipeNode in1 = node(graph, "In1", 600, 300);
        RecipeNode in2 = node(graph, "In2", 100, 310);
        RecipeNode sink = node(graph, "Sink", 50, 1200);
        CanvasGroupFrame frame = CanvasGroupFrame.createFromNodes("Group", List.of(in1, in2), CanvasGroupFrame.COLOR_BLUE);
        graph.addFrame(frame);
        graph.addConnection(source.getId(), 0, in1.getId(), 0);
        graph.addConnection(in1.getId(), 0, in2.getId(), 0);
        graph.addConnection(in2.getId(), 0, sink.getId(), 0);

        Assertions.assertNotNull(AutoAlignLayout.apply(graph, 16));

        List<RecipeNode> enclosed = frame.getEnclosedNodes(graph);
        Assertions.assertEquals(2, enclosed.size());
        Assertions.assertTrue(enclosed.contains(in1) && enclosed.contains(in2));
        Assertions.assertTrue(in1.getPosX() + in1.getCardWidth() < in2.getPosX(), "left to right inside the frame");
        Assertions.assertTrue(in1.getPosY() >= frame.getPosY() + CanvasGroupFrame.HEADER_HEIGHT, "cards below the frame header");
        Assertions.assertTrue(source.getPosX() + source.getCardWidth() < frame.getPosX(), "source left of the frame");
        Assertions.assertTrue(frame.getPosX() + frame.getWidth() < sink.getPosX(), "sink right of the frame");
        assertOnGrid(frame.getPosX(), 16, "frame x");
        assertOnGrid(frame.getPosY(), 16, "frame y");
        assertOnGrid(frame.getWidth(), 16, "frame width");

        Assertions.assertNull(AutoAlignLayout.apply(graph, 16), "an aligned page must stay as it is");
    }

    @Test
    public void testAutoAlignSettingIsOffByDefaultAndPersists() throws IOException {
        BoardManager bm = BoardManager.getInstance();
        Assertions.assertFalse(bm.isAutoAlignEnabled());
        bm.setAutoAlignEnabled(true);

        File tempFile = Files.createTempFile("gtcalc_board_auto_align", ".nbt").toFile();
        try {
            bm.saveToFile(tempFile);
            bm.resetToDefault();
            Assertions.assertFalse(bm.isAutoAlignEnabled());
            bm.loadFromFile(tempFile);
            Assertions.assertTrue(bm.isAutoAlignEnabled());
        } finally {
            tempFile.delete();
        }
    }
}
