package dev.spm.core.api.action.runtime;

import dev.spm.core.api.action.ActionChannel;
import dev.spm.core.api.action.ActionId;
import dev.spm.core.api.action.ActionPerspective;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Per-frame action selection output carrying both the third-person and the first-person layers.
 *
 * <p>Both selection lists are guaranteed to be sorted in ascending {@link ActionChannel#ordinal()}
 * order (the authoritative compositing layer order defined by the action catalog), with the channel
 * priority as the tie-breaker.
 *
 * @param thirdPerson third-person selections, already channel-ordered
 * @param firstPerson first-person selections, already channel-ordered
 */
public record ActionFrame(
        List<ActionSelection> thirdPerson,
        List<ActionSelection> firstPerson) {

    private static final Comparator<ActionSelection> CHANNEL_ORDER =
            Comparator.comparingInt((ActionSelection s) -> s.channel().ordinal())
                    .thenComparingInt(ActionSelection::priority);

    private static final ActionFrame EMPTY = new ActionFrame(List.of(), List.of());

    public ActionFrame {
        thirdPerson = normalizeOrder(thirdPerson);
        firstPerson = normalizeOrder(firstPerson);
    }

    private static List<ActionSelection> normalizeOrder(List<ActionSelection> input) {
        if (input == null || input.isEmpty()) {
            return List.of();
        }
        List<ActionSelection> sorted = new ArrayList<>(input.size());
        for (ActionSelection s : input) {
            sorted.add(Objects.requireNonNull(s, "selection"));
        }
        sorted.sort(CHANNEL_ORDER);
        return List.copyOf(sorted);
    }

    /**
     * Returns the shared frame with no selections in either perspective.
     *
     * @return the empty frame
     */
    public static ActionFrame empty() {
        return EMPTY;
    }

    /**
     * Returns the selections of one perspective.
     *
     * @param perspective the perspective
     * @return the immutable, channel-ordered selection list
     */
    public List<ActionSelection> forPerspective(ActionPerspective perspective) {
        Objects.requireNonNull(perspective, "perspective");
        return perspective == ActionPerspective.FIRST_PERSON ? this.firstPerson : this.thirdPerson;
    }

    /**
     * Returns every selection on one channel of one perspective, in selection order.
     *
     * @param perspective the perspective
     * @param channel the channel
     * @return the immutable selection list
     */
    public List<ActionSelection> byChannel(ActionPerspective perspective, ActionChannel channel) {
        Objects.requireNonNull(channel, "channel");
        List<ActionSelection> source = forPerspective(perspective);
        List<ActionSelection> out = new ArrayList<>();
        for (ActionSelection selection : source) {
            if (selection.channel() == channel) {
                out.add(selection);
            }
        }
        return List.copyOf(out);
    }

    /**
     * Returns the first selection on one channel of one perspective.
     *
     * @param perspective the perspective
     * @param channel the channel
     * @return the selection, or empty when the channel has none
     */
    public Optional<ActionSelection> firstForChannel(ActionPerspective perspective, ActionChannel channel) {
        Objects.requireNonNull(channel, "channel");
        for (ActionSelection selection : forPerspective(perspective)) {
            if (selection.channel() == channel) {
                return Optional.of(selection);
            }
        }
        return Optional.empty();
    }

    /**
     * Returns the selected action ids of one perspective, in channel order.
     *
     * @param perspective the perspective
     * @return the immutable id list
     */
    public List<ActionId> actionIds(ActionPerspective perspective) {
        List<ActionSelection> source = forPerspective(perspective);
        List<ActionId> ids = new ArrayList<>(source.size());
        for (ActionSelection s : source) {
            ids.add(s.actionId());
        }
        return List.copyOf(ids);
    }

    /**
     * Returns the resolved clip names of one perspective, in channel order, skipping selections
     * without a clip.
     *
     * @param perspective the perspective
     * @return the immutable clip-name list
     */
    public List<String> clipNames(ActionPerspective perspective) {
        List<ActionSelection> source = forPerspective(perspective);
        List<String> clips = new ArrayList<>(source.size());
        for (ActionSelection s : source) {
            if (s.clipName() != null) {
                clips.add(s.clipName());
            }
        }
        return List.copyOf(clips);
    }
}
