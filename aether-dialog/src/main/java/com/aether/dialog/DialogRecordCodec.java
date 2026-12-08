package com.aether.dialog;

@FunctionalInterface
public interface DialogRecordCodec<R extends Record> {
    R decode(DialogSubmission submission);
}
