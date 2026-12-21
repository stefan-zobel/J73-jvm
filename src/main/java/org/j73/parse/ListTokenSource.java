package org.j73.parse;

import java.util.List;

import org.j73.lex.Token;
import org.j73.lex.TokenKind;
import org.j73.pre.TokenSource;

/** Symbols that have already been read, such as the body of a directive. */
final class ListTokenSource implements TokenSource {

    private final List<Token> tokens;
    private final Token end;
    private int index;

    /** {@code end} is returned after the last token: an EOF at the place where the list ends. */
    ListTokenSource(List<Token> tokens, Token end) {
        this.tokens = List.copyOf(tokens);
        this.end = new Token(TokenKind.EOF, "", end.span(), true);
    }

    @Override
    public Token next(boolean expand) {
        return index < tokens.size() ? tokens.get(index++) : end;
    }

    @Override
    public Object snapshot() {
        return index;
    }

    @Override
    public void rewind(Object snapshot) {
        index = (Integer) snapshot;
    }
}
