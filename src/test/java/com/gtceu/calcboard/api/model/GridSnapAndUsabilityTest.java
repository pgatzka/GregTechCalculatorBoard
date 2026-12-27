package com.gtceu.calcboard.api.model;

import com.gtceu.calcboard.api.storage.BoardManager;
import com.gtceu.calcboard.api.type.GTVoltageTier;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

public class GridSnapAndUsabilityTest {

    @Test
    public void testCardSizeIsAlwaysMultipleOfGridSize() {
        BoardManager bm = BoardManager.getInstance();
        bm.resetToDefault();
        try {
            RecipeNode node = RecipeNode.create(
                    net.minecraft.resources.ResourceLocation.tryParse("gtceu:extractor"), "Extractor", 20, 30,
                    com.gtceu.calcboard.api.type.GTVoltageTier.LV);
            node.setCardWidth(301);
            node.setCardHeight(137);

            for (int gridSize : new int[]{4, 8, 16, 32}) {
                bm.setGridSnapSize(gridSize);
                Assertions.assertEquals(0, node.getCardWidth() % gridSize, "width at grid " + gridSize);
                Assertions.assertEquals(0, node.getCardHeight() % gridSize, "height at grid " + gridSize);
                Assertions.assertTrue(node.getCardWidth() >= 301 && node.getCardWidth() < 301 + gridSize);
                Assertions.assertTrue(node.getCardHeight() >= 137 && node.getCardHeight() < 137 + gridSize);
            }

            // The saved size does not depend on the grid
            Assertions.assertEquals(301, node.getStoredCardWidth());
            Assertions.assertEquals(137, node.getStoredCardHeight());
        } finally {
            bm.resetToDefault();
        }
    }

    @Test
    public void testGridSnapSizeCyclesThroughAllowedSizes() {
        BoardManager bm = BoardManager.getInstance();
        bm.resetToDefault();
        try {
            Assertions.assertEquals(16, bm.getGridSnapSize());
            Assertions.assertEquals(32, bm.cycleGridSnapSize());
            Assertions.assertEquals(4, bm.cycleGridSnapSize());
            Assertions.assertEquals(8, bm.cycleGridSnapSize());
            Assertions.assertEquals(16, bm.cycleGridSnapSize());

            // A size outside the list moves on to the next larger allowed size
            bm.setGridSnapSize(10);
            Assertions.assertEquals(16, bm.cycleGridSnapSize());
        } finally {
            bm.resetToDefault();
        }
    }

    @Test
    public void testBoardManagerGridSnapPersistence() throws IOException {
        BoardManager bm = BoardManager.getInstance();
        bm.resetToDefault();

        Assertions.assertFalse(bm.isGridSnapEnabled());
        Assertions.assertEquals(16, bm.getGridSnapSize());

        bm.setGridSnapEnabled(true);
        bm.setGridSnapSize(32);

        File tempFile = Files.createTempFile("gtcalc_board_test", ".nbt").toFile();
        try {
            bm.saveToFile(tempFile);

            bm.resetToDefault();
            Assertions.assertFalse(bm.isGridSnapEnabled());

            bm.loadFromFile(tempFile);
            Assertions.assertTrue(bm.isGridSnapEnabled());
            Assertions.assertEquals(32, bm.getGridSnapSize());
        } finally {
            if (tempFile.exists()) {
                tempFile.delete();
            }
        }
    }

    @Test
    public void testCustomParallelOverridesDefaultParallel() {
        RecipeNode node = RecipeNode.create("Centrifuge", 20.0, 30.0, GTVoltageTier.MV);
        node.setParallel(4);
        Assertions.assertEquals(4, node.getTotalParallel());

        // Custom parallel 3 (e.g. specialized batch run)
        node.setCustomParallel(3);
        Assertions.assertEquals(3, node.getTotalParallel());

        // Reset custom parallel -> fallback to hardware parallel (4)
        node.setCustomParallel(0);
        Assertions.assertEquals(4, node.getTotalParallel());
    }

    @Test
    public void testBoardManagerDebugInfoPersistence() throws IOException {
        BoardManager bm = BoardManager.getInstance();
        bm.resetToDefault();

        Assertions.assertFalse(bm.isShowDebugInfo(), "Debug info must be disabled by default");

        bm.toggleDebugInfo();
        Assertions.assertTrue(bm.isShowDebugInfo());

        bm.toggleDebugInfo();
        Assertions.assertFalse(bm.isShowDebugInfo());

        bm.setShowDebugInfo(true);

        File tempFile = Files.createTempFile("gtcalc_board_debug_test", ".nbt").toFile();
        try {
            bm.saveToFile(tempFile);

            bm.resetToDefault();
            Assertions.assertFalse(bm.isShowDebugInfo(), "resetToDefault must reset showDebugInfo to false");

            bm.loadFromFile(tempFile);
            Assertions.assertTrue(bm.isShowDebugInfo(), "loadFromFile must restore showDebugInfo state");
        } finally {
            if (tempFile.exists()) {
                tempFile.delete();
            }
        }
    }
}
