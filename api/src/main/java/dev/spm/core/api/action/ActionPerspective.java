package dev.spm.core.api.action;

/** Which camera perspective an action is resolved for. */
public enum ActionPerspective {
    /** The full model as seen by others or in third-person view. */
    THIRD_PERSON,
    /** The first-person arm view; resolved against first-person clips only. */
    FIRST_PERSON
}
