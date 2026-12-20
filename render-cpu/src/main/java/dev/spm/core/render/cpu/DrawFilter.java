package dev.spm.core.render.cpu;

@FunctionalInterface
public interface DrawFilter {
    boolean include(int part, int material, boolean transparent);
    DrawFilter ALL = (part, material, transparent) -> true;
}
