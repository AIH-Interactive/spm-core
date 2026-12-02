package dev.spm.core.api.action;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Format binder for YesSteveModel packs ({@link ActionFormatKind#YSM}).
 *
 * <p>Resolves model clips using explicit {@code ysm.json} {@code action_bindings} first, then
 * YSM convention clip names (for example {@code idle}, {@code hold_mainhand:sword},
 * {@code extra0}), and finally ordered regex rules for YSM conditional tags ({@code #}/{@code $}).
 */
public final class YsmBinder implements FormatBinder {
    /** Singleton instance. */
    public static final YsmBinder INSTANCE = new YsmBinder();

    private YsmBinder() {
    }

    @Override
    public ActionFormatKind format() {
        return ActionFormatKind.YSM;
    }

    @Override
    public ActionBindingTable bind(
            ActionCatalog catalog,
            ModelClipInventory inventory,
            Map<ActionId, String> explicitThirdPerson,
            Map<ActionId, String> explicitFirstPerson) {
        if (catalog == null) {
            throw new IllegalArgumentException("catalog must not be null");
        }
        ModelClipInventory clips = inventory == null ? ModelClipInventory.empty() : inventory;
        ActionBindingTable.Builder builder = ActionBindingTable.builder()
                .thirdPersonClips(clips.thirdPersonClips())
                .firstPersonClips(clips.firstPersonClips())
                .explicitAll(ActionPerspective.THIRD_PERSON, explicitThirdPerson)
                .explicitAll(ActionPerspective.FIRST_PERSON, explicitFirstPerson);

        for (ActionDescriptor descriptor : catalog.descriptors()) {
            if (!descriptor.supports(ActionFormatKind.YSM)) {
                continue;
            }
            ActionId id = descriptor.id();
            List<String> conventions = conventionNames(id);
            if (!conventions.isEmpty()) {
                if (!descriptor.firstPersonOnly()) {
                    builder.convention(ActionPerspective.THIRD_PERSON, id, conventions);
                }
                if (acceptsFirstPerson(descriptor)) {
                    builder.convention(ActionPerspective.FIRST_PERSON, id, conventions);
                }
            }
            Pattern regex = conditionalPattern(id);
            if (regex != null) {
                if (!descriptor.firstPersonOnly()) {
                    builder.regexRule(new ActionBindingTable.RegexRule(
                            id, ActionPerspective.THIRD_PERSON, regex, "ysm-tag:" + id.path()));
                }
                if (acceptsFirstPerson(descriptor)) {
                    builder.regexRule(new ActionBindingTable.RegexRule(
                            id, ActionPerspective.FIRST_PERSON, regex, "ysm-tag:" + id.path()));
                }
            }
        }
        return builder.build();
    }

    private static boolean acceptsFirstPerson(ActionDescriptor descriptor) {
        return switch (descriptor.channel()) {
            case FIRST_PERSON, ITEM_HOLD, ITEM_USE, ITEM_SWING, LOCOMOTION -> true;
            default -> descriptor.firstPersonOnly();
        };
    }

    private static List<String> conventionNames(ActionId id) {
        String base = id.base();
        String variant = id.variant().orElse(null);
        return switch (base) {
            case "item_hold" -> {
                if ("generic".equals(variant)) {
                    yield List.of("hold_mainhand", "hold_mainhand:generic");
                }
                yield variant == null ? List.of("hold_mainhand") : List.of("hold_mainhand:" + variant);
            }
            case "item_use" -> {
                if ("generic".equals(variant)) {
                    yield List.of("use_mainhand", "use_mainhand:generic");
                }
                yield variant == null ? List.of("use_mainhand") : List.of("use_mainhand:" + variant);
            }
            case "item_swing" -> {
                if ("empty".equals(variant)) {
                    yield List.of("attack_empty");
                }
                if ("generic".equals(variant)) {
                    yield List.of("swing_hand", "swing", "swing:generic");
                }
                yield variant == null ? List.of("swing_hand", "swing") : List.of("swing:" + variant);
            }
            case "lance_hold" -> List.of("lance_stand", "hold_mainhand:lance");
            case "lance_charge" -> List.of("lance_charge", "use_mainhand:lance");
            case "lance_thrust" -> List.of("lance_thrust", "swing:lance");
            case "lance_jab" -> List.of("lance_jab");
            case "lance_lunge" -> List.of("lance_lunge");
            case "lance_ride_hold" -> List.of("lance_riding_idle");
            case "lance_ride_charge" -> List.of("lance_riding_charge");
            case "lance_fall_flying_charge" -> List.of("lance_fall_flying_charge");
            case "emote_slot" -> variant == null ? List.of() : List.of("extra" + variant);
            case "armor" -> variant == null ? List.of() : List.of(variant + ":default", variant);
            case "parallel_slot" -> variant == null ? List.of() : List.of("parallel_" + variant);
            case "pre_parallel_slot" -> variant == null ? List.of() : List.of("pre_parallel_" + variant);
            case "first_person" -> variant == null ? List.of() : List.of(variant);
            default -> {
                if (base.startsWith("compat.")) {
                    yield List.of(base.substring("compat.".length()) + ":default");
                }
                yield variant == null ? List.of(base) : List.of(base + ":" + variant);
            }
        };
    }

    private static Pattern conditionalPattern(ActionId id) {
        String base = id.base();
        String variant = id.variant().orElse(null);
        return switch (base) {
            case "item_hold" -> {
                if ("generic".equals(variant) || variant == null) {
                    yield Pattern.compile("^hold_mainhand(?:[#$].*)?$");
                }
                yield Pattern.compile("^hold_mainhand:" + Pattern.quote(variant) + "(?:[#$].*)?$");
            }
            case "item_use" -> {
                if ("generic".equals(variant) || variant == null) {
                    yield Pattern.compile("^use_mainhand(?:[#$].*)?$");
                }
                yield Pattern.compile("^use_mainhand:" + Pattern.quote(variant) + "(?:[#$].*)?$");
            }
            case "item_swing" -> {
                if ("empty".equals(variant)) {
                    yield Pattern.compile("^attack_empty(?:[#$].*)?$");
                }
                if ("generic".equals(variant) || variant == null) {
                    yield Pattern.compile("^swing(?:_hand)?(?:[#$].*)?$");
                }
                yield Pattern.compile("^swing:" + Pattern.quote(variant) + "(?:[#$].*)?$");
            }
            default -> null;
        };
    }
}
