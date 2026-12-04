package com.crystalgraphics.storage.web;

import java.io.IOException;

/**
 * Why a web address could not be used or fetched, in words.
 *
 * <pre>{@code
 * try {
 *     CgWebUrl url = CgWebUrl.parse(text);
 *     CgWebPolicy.client().check(url);
 * } catch (CgWebException e) {
 *     LOG.warn("Not fetched: {}", e.getMessage());     // "ftp://x/ : only https and http are fetched"
 * }
 * }</pre>
 */
public class CgWebException extends IOException {

    private final int status;

    public CgWebException(String message) {
        super(message);
        status = 0;
    }

    public CgWebException(String message, int status) {
        super(message);
        this.status = status;
    }

    public CgWebException(String message, Throwable cause) {
        super(message, cause);
        status = 0;
    }

    /** The HTTP status the server answered, or 0 when the failure was not a status. */
    public int status() {
        return status;
    }
}
