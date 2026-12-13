package qupath.ext.qpsc.ui;

import java.util.Locale;
import javafx.animation.KeyFrame;
import javafx.animation.KeyValue;
import javafx.animation.Timeline;
import javafx.beans.value.ChangeListener;
import javafx.scene.Node;
import javafx.scene.effect.DropShadow;
import javafx.scene.effect.Effect;
import javafx.util.Duration;
import qupath.ext.qpsc.ui.style.Fill;

/**
 * A single reusable "attention pulse" that points the operator at the next action.
 *
 * <p>Animates a soft colored glow (a pulsing {@link DropShadow}) on ONE node at a time. Call
 * {@link #highlight(Node, Fill)} to move the pulse to a node (re-targeting the same node is a
 * no-op so it does not restart), or {@link #clear()} to stop and remove the effect. One instance
 * owns at most one active pulse, so wiring "the next step" is just repeated {@code highlight(...)}
 * calls as state advances.
 *
 * <p>The glow's color is a qpsc.css token (class {@code q-pulse} plus {@code q-pulse-<color>}),
 * so it follows the light and dark themes; this class only animates the radius of the shadow
 * the stylesheet creates. In a scene without qpsc.css there is no glow. FX-thread only. The glow
 * is an overlay effect and does not change layout.
 */
public final class AttentionPulse {

    static final String PULSE_CLASS = "q-pulse";

    private Timeline timeline;
    private Node target;
    private String colorClass;
    private final ChangeListener<Effect> onEffect = (obs, o, n) -> animate(n);

    /**
     * Moves the pulse to {@code node}, glowing in {@code color}'s token. Passing the node that is
     * already pulsing does nothing (keeps the animation smooth). Passing {@code null} clears any
     * active pulse.
     *
     * @param node the node to point at
     * @param color the color, usually the step color the instructions name the button by
     */
    public void highlight(Node node, Fill color) {
        if (node == target && timeline != null) {
            return;
        }
        clear();
        if (node == null || color == null) {
            return;
        }
        target = node;
        colorClass = colorClass(color);
        node.getStyleClass().addAll(PULSE_CLASS, colorClass);
        node.effectProperty().addListener(onEffect);
        node.applyCss();
        animate(node.getEffect());
    }

    /** The qpsc.css class that names the glow color for a fill, e.g. q-pulse-step-blue. */
    static String colorClass(Fill color) {
        return "q-pulse-" + color.name().toLowerCase(Locale.ROOT).replace('_', '-');
    }

    /** (Re)starts the animation on the shadow the stylesheet made; it makes a new one on restyle. */
    private void animate(Effect effect) {
        if (timeline != null) {
            timeline.stop();
            timeline = null;
        }
        if (!(effect instanceof DropShadow glow)) {
            return;
        }
        timeline = new Timeline(
                new KeyFrame(Duration.ZERO, new KeyValue(glow.radiusProperty(), 0.0)),
                new KeyFrame(Duration.seconds(0.75), new KeyValue(glow.radiusProperty(), 20.0)));
        timeline.setAutoReverse(true);
        timeline.setCycleCount(Timeline.INDEFINITE);
        timeline.play();
    }

    /** Stops the pulse (if any) and removes the glow from the current target. */
    public void clear() {
        if (timeline != null) {
            timeline.stop();
            timeline = null;
        }
        if (target != null) {
            target.effectProperty().removeListener(onEffect);
            target.getStyleClass().removeAll(PULSE_CLASS, colorClass);
            target = null;
            colorClass = null;
        }
    }
}
