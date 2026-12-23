package com.lightningpom.core.build;

/** No build configuration under this id in the caller's tenant; the answer is the same 404 every absence gets. */
public class BuildConfigNotFoundException extends IllegalStateException {
    public BuildConfigNotFoundException(String message) {
        super(message);
    }
}
