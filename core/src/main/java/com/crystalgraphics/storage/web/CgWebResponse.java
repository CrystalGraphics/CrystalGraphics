package com.crystalgraphics.storage.web;

import javax.annotation.Nullable;
import java.util.Locale;
import java.util.Map;

/**
 * What a server answered: a body, or that the one held is still good.
 *
 * <pre>{@code
 * CgWebResponse response = CgWebTransport.request(url).ifNoneMatch(etag).send();
 * if (response.notModified()) keep(old);
 * else store(response.body(), response.header("ETag"), response.header("Cache-Control"));
 * }</pre>
 *
 * @param status         200 (or 203), or 304 to a conditional request
 * @param url            the URL that answered, after redirects
 * @param headers        the caching and type headers, by lower-case name; read through {@link #header}
 * @param body           the decoded bytes; empty for a 304
 * @param requestMillis  the clock when the request was sent
 * @param responseMillis the clock when its headers arrived
 */
public record CgWebResponse(int status, CgWebUrl url, Map<String, String> headers, byte[] body, long requestMillis,
                            long responseMillis) {

    /** The 304: what is held is current. */
    public boolean notModified() {
        return status == 304;
    }

    /** A kept header's value, repeated ones joined by commas, or null. */
    @Nullable
    public String header(String name) {
        return headers.get(name.toLowerCase(Locale.ROOT));
    }
}
