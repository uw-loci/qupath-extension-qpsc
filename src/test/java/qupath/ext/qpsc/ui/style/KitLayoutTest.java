package qupath.ext.qpsc.ui.style;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static qupath.ext.qpsc.ui.style.FxSupport.fx;

import java.util.ArrayList;
import java.util.List;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.scene.Group;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ChoiceBox;
import javafx.scene.control.Label;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import qupath.ext.qpsc.ui.style.ModalityColors.Theme;

/**
 * Layout promises of the kit that the phase-2 windows leaned on: a band's subtitle wraps and its
 * trailing buttons keep their words; a section rail is as wide as its longest item (220 px at
 * least) and has a footer slot pinned under the shown section; a disabled ChoiceBox reads at 3:1.
 */
class KitLayoutTest {

    static final ModalityIdentity PPM = QpscStyleRenderTest.PPM;
    static final String LONG_SUBTITLE = "Collect background images for flat-field correction at every angle the"
            + " current modality uses, then check them against the saved profile.";

    @BeforeAll
    static void setUp() {
        FxSupport.startToolkit();
        ModalityPalette.setInstanceForTests(ModalityPalette.inMemory(QpscStyleRenderTest.PALETTE));
    }

    /** Lays a root out in a themed scene the way a window sized to its content is. */
    static List<String> scanAt(Region root, double w) {
        Scene s = FxSupport.themedScene(root, Theme.LIGHT, w, 3000);
        FxSupport.settle(root, w, 3000);
        double h = Math.ceil(root.prefHeight(w)) + 1;
        s.setRoot(new Group());
        FxSupport.themedScene(root, Theme.LIGHT, w, h);
        FxSupport.settle(root, w, h);
        return new ArrayList<>(StyleAudit.scan(root, w));
    }

    @Test
    void bandSubtitleWrapsAndTrailingButtonsKeepTheirWords() throws Exception {
        List<String> found = fx(() -> {
            ModalityBand band = new ModalityBand(
                    new ReadOnlyObjectWrapper<>(PPM),
                    "Background Collection",
                    LONG_SUBTITLE,
                    new Button("Advice"),
                    new Button("?"));
            // A BorderPane asks its top for a height without a width, as a DialogPane header does.
            BorderPane root = new BorderPane(new Label("body"));
            root.setTop(band);
            return scanAt(root, 420);
        });
        assertEquals(List.of(), found, "band at 420 px");
    }

    @Test
    void railIsAsWideAsItsLongestItemAndHasAPinnedFooter() throws Exception {
        double[] widths = fx(() -> {
            SectionRail shortRail = new SectionRail("SETUP");
            shortRail.addSection("Region", null, new Label("a"));
            SectionRail longRail = new SectionRail("SETUP");
            longRail.addSection("Region", null, new Label("a"));
            SectionRail.Section s =
                    longRail.addSection("Acquisition Region and Overlap Between Tiles", null, new Label("b"));
            s.setState(SectionRail.State.ATTENTION, "Fix");
            Label footer = new Label("Acquisition Preview: 49 tiles");
            longRail.setFooter(footer);
            FxSupport.themedScene(new VBox(shortRail, longRail), Theme.LIGHT, 900, 600);
            shortRail.applyCss();
            longRail.applyCss();
            VBox column = longRail.railColumn();
            double itemsWidth = 0;
            for (var n : column.getChildren()) {
                itemsWidth = Math.max(itemsWidth, n.prefWidth(-1));
            }
            boolean footerUnderBody = longRail.getFooter() == footer
                    && footer.getParent() != null
                    && footer.getParent().getParent() == longRail.getCenter();
            return new double[] {
                shortRail.railColumn().prefWidth(-1),
                column.prefWidth(-1),
                itemsWidth + column.snappedLeftInset() + column.snappedRightInset(),
                footerUnderBody ? 1 : 0
            };
        });
        assertEquals(220, widths[0], 0.5, "a rail of short items is 220 px");
        assertTrue(widths[1] + 0.5 >= widths[2], "rail " + widths[1] + " px < its longest item " + widths[2]);
        assertEquals(1, widths[3], "footer sits in the column under the body");
    }

    @Test
    void disabledChoiceBoxReadsAtThreeToOne() throws Exception {
        List<StyleAudit.Finding> under = fx(() -> {
            ChoiceBox<String> cb = new ChoiceBox<>();
            cb.getItems().add("LOCI_20x_PlanApo");
            cb.setValue("LOCI_20x_PlanApo");
            cb.setDisable(true);
            VBox body = new VBox(cb);
            body.getStyleClass().add("q-body");
            VBox card = new VBox(body);
            card.getStyleClass().add("q-card");
            Scene s = FxSupport.themedScene(card, Theme.LIGHT, 300, 120);
            FxSupport.settle(card, 300, 120);
            card.snapshot(null, null);
            FxSupport.settle(card, 300, 120);
            WritableImage img = FxSupport.snapshot(card);
            List<StyleAudit.Finding> out = new ArrayList<>();
            for (StyleAudit.Finding f : StyleAudit.measure(card, img)) {
                if (f.under()) {
                    out.add(f);
                }
            }
            assertSame(s, card.getScene());
            return out;
        });
        assertEquals(List.of(), under, "disabled ChoiceBox contrast");
    }
}
