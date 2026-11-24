package com.lightningpom.runner;

/** One build client invocation's outcome: its exit code and its bounded output tail. */
record CommandOutput(int exit, String text) {}
