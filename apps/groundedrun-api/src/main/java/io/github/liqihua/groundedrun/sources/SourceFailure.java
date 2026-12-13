package io.github.liqihua.groundedrun.sources;

/** Only user-facing messages may be passed here. Never include response bodies or credentials. */
final class SourceFailure extends RuntimeException {
    enum Reason {
        TEMPORARY,
        DENIED,
        UNAUTHORIZED,
        LIMITED
    }

    final Reason reason;

    SourceFailure(String message) {
        this(message, Reason.TEMPORARY);
    }

    SourceFailure(String message, Reason reason) {
        super(message);
        this.reason = reason;
    }
}
