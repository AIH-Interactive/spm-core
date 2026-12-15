package dev.spm.core.format.mxc;

import java.util.Objects;

/** Parsed container wire version; {@code 0.1.x-unstable} is the accepted development range. */
public record ContainerVersion(int major, int minor, int patch, String qualifier) implements Comparable<ContainerVersion> {
    public ContainerVersion {
        if (major < 0 || major > 255 || minor < 0 || minor > 65535 || patch < 0 || patch > 65535) {
            throw new IllegalArgumentException("Container version component out of range");
        }
        Objects.requireNonNull(qualifier);
    }

    /** Whether this exact version belongs to the accepted 0.1.x-unstable development range. */
    public boolean accepted() {
        return major == 0 && minor == 1 && "unstable".equals(qualifier);
    }

    /** Whether the version is older than the 0.1.2 official baseline. */
    public boolean precedesBaseline() {
        return major == 0 && minor == 1 && patch < 2 && "unstable".equals(qualifier);
    }

    @Override public String toString() {
        return major + "." + minor + "." + patch + (qualifier.isEmpty() ? "" : "-" + qualifier);
    }

    @Override public int compareTo(ContainerVersion other) {
        int result = Integer.compare(major, other.major);
        if (result == 0) result = Integer.compare(minor, other.minor);
        if (result == 0) result = Integer.compare(patch, other.patch);
        if (result == 0) result = qualifier.compareTo(other.qualifier);
        return result;
    }

    /** Parses the canonical {@code major.minor.patch[-qualifier]} spelling used by schema property 0. */
    public static ContainerVersion parse(String text) {
        Objects.requireNonNull(text);
        String[] parts = text.split("-", 2);
        String[] numbers = parts[0].split("\\.", -1);
        if (numbers.length != 3) throw new IllegalArgumentException("Invalid version: " + text);
        try {
            return new ContainerVersion(Integer.parseInt(numbers[0]), Integer.parseInt(numbers[1]),
                    Integer.parseInt(numbers[2]), parts.length == 2 ? parts[1] : "");
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("Invalid version: " + text, invalid);
        }
    }
}
