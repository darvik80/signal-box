package dev.cogitor.signal.web;

import dev.cogitor.signal.domain.ApiToken;
import dev.cogitor.signal.domain.TokenScope;
import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Bound from {@code settings/mcp.html}. The secret is not a field: it is generated on creation and never
 * read back, so no form can carry one in.
 */
@Getter
@Setter
public class TokenForm {

    private String name;
    private List<TokenScope> scopes;
    private Long expiresInDays;
    private boolean enabled = true;

    public static TokenForm empty() {
        TokenForm form = new TokenForm();
        // a new token starts read-only: widening it is a decision the operator makes on purpose
        form.scopes = new ArrayList<>(List.of(TokenScope.READ));
        return form;
    }

    public static TokenForm of(ApiToken token) {
        TokenForm form = new TokenForm();
        form.name = token.name();
        form.scopes = new ArrayList<>(token.granted());
        form.enabled = token.enabled();
        return form;
    }

    /**
     * The scope set the service stores. Duplicate checkboxes collapse into one entry, and an unticked form
     * yields an empty set rather than {@code null} so validation can report it as a missing choice.
     */
    public Set<TokenScope> granted() {
        Set<TokenScope> granted = EnumSet.noneOf(TokenScope.class);
        if (scopes != null) {
            for (TokenScope scope : scopes) {
                if (scope != null) {
                    granted.add(scope);
                }
            }
        }
        return granted;
    }

    public boolean grants(TokenScope scope) {
        return scopes != null && scopes.contains(scope);
    }
}
