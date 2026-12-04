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

    public CgWebException(String message) {
        super(message);
    }

    public CgWebException(String message, Throwable cause) {
        super(message, cause);
    }
}
