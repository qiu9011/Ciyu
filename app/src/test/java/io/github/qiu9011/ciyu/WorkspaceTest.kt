package io.github.qiu9011.ciyu

import org.junit.Assert.*
import org.junit.Test

class WorkspaceTest {
    @Test fun splitRequiresTwoReadablePanes() {
        assertFalse(workspace(759, 900, 1f, null).split)
        assertTrue(workspace(760, 400, 1f, null).split)
        assertFalse(workspace(820, 700, 1.6f, null).split)
        assertFalse(workspace(850, 360, 1f, null).split)
        assertFalse(workspace(1200, 850, 1f, null, single=true).split)
    }

    @Test fun creaseAndHingeNeverIntersectEitherPane() {
        for (fold in listOf(Fold(true, 400, 400), Fold(true, 350, 399), Fold(false, 390, 408))) {
            val (first, second) = workspace(900, 820, 1f, fold)
            val right = requireNotNull(second)
            if (fold.vertical) {
                assertTrue(first.x + first.width <= fold.start - 8)
                assertTrue(right.x >= fold.end + 8)
            } else {
                assertTrue(first.y + first.height <= fold.start - 8)
                assertTrue(right.y >= fold.end + 8)
            }
        }
    }

    @Test fun offCenterHingeAndExternalEditorUseLargerSafeRegion() {
        assertEquals(Pane(168, 0, 732, 820), workspace(900, 820, 1f, Fold(true, 144, 160)).list)
        assertEquals(Pane(0, 428, 750, 550), workspace(750, 978, 1f, Fold(false, 420, 420), true).list)
        assertEquals(workspace(360, 600, 1f, null), workspace(360, 600, 1f, Fold(true, 600, 610)))
    }

    @Test fun resizeBoundsAndGutters() {
        for (w in 240..2400 step 7) for (h in listOf(190, 399, 400, 900)) {
            val (first, second) = workspace(w, h, 1f, null)
            for (pane in listOfNotNull(first, second)) {
                assertTrue(pane.x >= 0 && pane.y >= 0 && pane.width in 1..760)
                assertTrue(pane.x + pane.width <= w && pane.y + pane.height <= h)
            }
            if (second != null) assertEquals(12, second.x - first.x - first.width)
        }
    }
}
