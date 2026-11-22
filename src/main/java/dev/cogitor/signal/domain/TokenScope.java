package dev.cogitor.signal.domain;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * What an API token is allowed to do. MCP tools declare the scope they need, so a token handed to a
 * read-only integration can never mutate the mailbox.
 *
 * <p>Scopes are cumulative, never hierarchical: {@link #RUN} does not imply {@link #WRITE}.
 */
public enum TokenScope {

    /** Inspect accounts, messages, folders, rules, processors and job history. */
    READ,

    /** Create, update, delete and triage: the operations that change stored data. */
    WRITE,

    /** Start work: mail polling, connection tests and batch jobs. */
    RUN;

    /**
     * Every scope, in declaration order; used as the default of a new token.
     */
    public static Set<TokenScope> all() {
        return EnumSet.allOf(TokenScope.class);
    }

    /**
     * Parses the stored comma separated list. Unknown names are skipped rather than failing the request:
     * a scope removed from this enum must not lock an older token out of the API entirely.
     */
    public static Set<TokenScope> parse(String stored) {
        Set<TokenScope> scopes = new LinkedHashSet<>();
        if (stored == null || stored.isBlank()) {
            return scopes;
        }
        for (String name : Arrays.asList(stored.split(","))) {
            String candidate = name.trim().toUpperCase(Locale.ROOT);
            if (candidate.isEmpty()) {
                continue;
            }
            try {
                scopes.add(valueOf(candidate));
            } catch (IllegalArgumentException e) {
                // unknown scope: ignore it
            }
        }
        return scopes;
    }

    /**
     * The form stored in {@code api_token.scopes}.
     */
    public static String format(Set<TokenScope> scopes) {
        return scopes.stream().map(Enum::name).collect(Collectors.joining(","));
    }
}
