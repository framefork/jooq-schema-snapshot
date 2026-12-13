package org.framefork.jooq.schema.snapshot.postgres;

import java.io.Serial;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.framefork.schema.dump.format.PostgresBodyQuote;

/**
 * A cursor over the tokens of one statement of PostgreSQL DDL, or over a part of them, such as what stands between two parentheses. Every cursor of a
 * statement shares its source text, so a {@link SyntaxException} says where in the statement it happened.
 *
 * <p>It knows the tokens that PostgreSQL's own deparser prints: words, {@code "quoted identifiers"}, {@code 'strings'}, whose quotes are doubled
 * inside, and every other character on its own. The body of a routine is one token, whatever is in it, see {@link #endOfBody}.
 */
final class PostgresTokens
{

    private enum Type
    {
        WORD, QUOTED_IDENTIFIER, STRING, BODY, SYMBOL
    }

    /** A token, and where it stands in the statement. */
    private record Token(Type type, String text, int start, int end)
    {

        boolean is(String word)
        {
            return (type == Type.WORD || type == Type.SYMBOL) && text.equalsIgnoreCase(word);
        }

        boolean isIdentifier()
        {
            return type == Type.WORD || type == Type.QUOTED_IDENTIFIER;
        }
    }

    /** Text that is not what the reader expects at this place of the statement. */
    static final class SyntaxException extends RuntimeException
    {

        @Serial
        private static final long serialVersionUID = 1L;

        private final int offset;

        SyntaxException(String message, int offset)
        {
            super(message);
            this.offset = offset;
        }

        /** Where in the statement's text. */
        int offset()
        {
            return offset;
        }
    }

    /** The words an attribute of a column starts with. All but GENERATED are reserved, so PostgreSQL quotes a name that is one of them. */
    private static final String[] COLUMN_ATTRIBUTES = {"CHECK", "COLLATE", "CONSTRAINT", "DEFAULT", "GENERATED", "NOT", "PRIMARY", "REFERENCES", "UNIQUE"};

    private static final Pattern BODY_QUOTE = Pattern.compile("\\$(?:[\\p{L}_][\\p{L}\\p{N}_]*)?\\$|" + PostgresBodyQuote.QUOTE.pattern());

    private final String sql;
    private final List<Token> tokens;
    private int next;

    /** @throws SyntaxException when a quote is not closed */
    PostgresTokens(String sql)
    {
        this(sql, tokenize(sql));
    }

    private PostgresTokens(String sql, List<Token> tokens)
    {
        this.sql = sql;
        this.tokens = tokens;
    }

    boolean done()
    {
        return next >= tokens.size();
    }

    /** Whether the next tokens are these words or symbols, ignoring case. A quoted identifier is never one of them. */
    boolean at(String... words)
    {
        for (int i = 0; i < words.length; i++) {
            if (next + i >= tokens.size() || !tokens.get(next + i).is(words[i])) {
                return false;
            }
        }
        return true;
    }

    /** Moves past these words or symbols when the cursor is {@link #at} them. */
    boolean accept(String... words)
    {
        if (!at(words)) {
            return false;
        }
        next += words.length;
        return true;
    }

    void expect(String... words)
    {
        if (!accept(words)) {
            throw fail("expected " + String.join(" ", words));
        }
    }

    /** Fails unless every token is read. */
    void expectEnd()
    {
        if (!done()) {
            throw fail("expected nothing more");
        }
    }

    /** Whether the next token is an identifier, quoted or not. */
    boolean atIdentifier()
    {
        return !done() && tokens.get(next).isIdentifier();
    }

    /** Whether the next token is a quoted identifier. */
    boolean atQuotedIdentifier()
    {
        return !done() && tokens.get(next).type() == Type.QUOTED_IDENTIFIER;
    }

    /** Whether the next two tokens are identifiers, quoted or not. */
    boolean atTwoIdentifiers()
    {
        return atIdentifier() && next + 1 < tokens.size() && tokens.get(next + 1).isIdentifier();
    }

    /** A cursor over the rest of the tokens; this one stays where it is. */
    PostgresTokens lookAhead()
    {
        return new PostgresTokens(sql, tokens.subList(next, tokens.size()));
    }

    /** Moves past the body of a routine that comes after whatever else is here. It fails unless there is one, at the end. */
    void expectBodyAtEnd()
    {
        while (!done() && tokens.get(next).type() != Type.BODY) {
            next++;
        }
        if (done()) {
            throw fail("expected the body of the routine in dollar quotes");
        }
        next++;
        expectEnd();
    }

    /** The next token as an identifier, without its quotes. */
    String identifier()
    {
        if (!atIdentifier()) {
            throw fail("expected a name");
        }
        Token token = tokens.get(next++);
        return token.type() == Type.WORD ? token.text().toLowerCase(Locale.ROOT) : unquote(token.text(), "\"");
    }

    /** {@code schema.name}. */
    PostgresName qualifiedName()
    {
        String schema = identifier();
        if (!accept(".")) {
            throw fail("expected the name with its schema, " + schema + " and a dot");
        }
        return new PostgresName(schema, identifier());
    }

    /** The value of the string literal here: {@code 'text'}, or {@code E'text'} with the escapes the dumper writes. */
    String string()
    {
        boolean escaped = accept("E");
        if (done() || tokens.get(next).type() != Type.STRING) {
            throw fail("expected a string");
        }
        String value = unquote(tokens.get(next++).text(), "'");
        return escaped ? unescape(value) : value;
    }

    /** The whole number here. */
    BigInteger integer()
    {
        boolean negative = accept("-");
        if (done() || !tokens.get(next).text().matches("\\d+")) {
            throw fail("expected a whole number");
        }
        BigInteger value = new BigInteger(tokens.get(next++).text());
        return negative ? value.negate() : value;
    }

    /** The next token, whatever it is, as it is written. */
    String token()
    {
        if (done()) {
            throw fail("expected more");
        }
        return tokens.get(next++).text();
    }

    /** A cursor over what stands between the parentheses here; this one moves past them. */
    PostgresTokens parenthesized()
    {
        expect("(");
        int start = next;
        for (int depth = 1; !done(); next++) {
            if (at("(")) {
                depth++;
            } else if (at(")") && --depth == 0) {
                return new PostgresTokens(sql, tokens.subList(start, next++));
            }
        }
        throw fail("expected a closing parenthesis");
    }

    /**
     * A cursor over the tokens up to one of these words outside parentheses, or up to the end; this one stops before the word. A word next to a dot is a
     * part of a name.
     */
    PostgresTokens until(String... words)
    {
        int start = next;
        int depth = 0;
        for (; !done(); next++) {
            Token token = tokens.get(next);
            if (depth == 0 && List.of(words).stream().anyMatch(token::is) && !isNextToDot(next)) {
                break;
            }
            if (token.is("(") || token.is("[")) {
                depth++;
            } else if (token.is(")") || token.is("]")) {
                depth--;
            }
        }
        return new PostgresTokens(sql, tokens.subList(start, next));
    }

    private boolean isNextToDot(int index)
    {
        return (index > 0 && tokens.get(index - 1).is(".")) || (index + 1 < tokens.size() && tokens.get(index + 1).is("."));
    }

    /** Cursors over the parts between the commas outside parentheses and brackets; none when there is nothing left. This one moves to its end. */
    List<PostgresTokens> commaSeparated()
    {
        List<PostgresTokens> result = new ArrayList<>();
        while (!done()) {
            PostgresTokens part = until(",");
            if (part.done() || (accept(",") && done())) {
                throw fail("expected an element of the list");
            }
            result.add(part);
        }
        return result;
    }

    /** The text from the next token to the end of this cursor, which moves there. */
    String text()
    {
        if (done()) {
            return "";
        }
        String text = sql.substring(tokens.get(next).start(), tokens.getLast().end());
        next = tokens.size();
        return text;
    }

    /** The text from the last token read to the end of the statement, with the white space between them. This moves to the end. */
    String rest()
    {
        int start = next == 0 ? 0 : tokens.get(next - 1).end();
        next = tokens.size();
        return sql.substring(start);
    }

    /**
     * The expression of the default of a column or domain, which follows the last token read and one space, to the end of this cursor, which moves there. PostgreSQL
     * starts some expressions, such as a {@code CASE}, with a line break, and jOOQ generates it.
     *
     * <p>It fails when another attribute follows. PostgreSQL puts anything in an expression that uses one of their words into parentheses.
     */
    String defaultExpression()
    {
        if (done()) {
            throw fail("expected an expression");
        }
        int start = tokens.get(next - 1).end();
        untilColumnAttribute();
        if (!done()) {
            throw fail("expected nothing after the default");
        }
        String text = textFrom(start);
        return text.startsWith(" ") ? text.substring(1) : text;
    }

    /** A cursor over the tokens up to the next attribute of a column, or up to the end; this one stops before the attribute. */
    PostgresTokens untilColumnAttribute()
    {
        int start = next;
        until(COLUMN_ATTRIBUTES);
        // A name, which is not quoted.
        while (at("GENERATED") && !at("GENERATED", "ALWAYS") && !at("GENERATED", "BY")) {
            next++;
            until(COLUMN_ATTRIBUTES);
        }
        return new PostgresTokens(sql, tokens.subList(start, next));
    }

    /** The text of the statement from {@code start}, an earlier {@link #offset()}, to the last token read. */
    String textFrom(int start)
    {
        return sql.substring(start, tokens.get(next - 1).end());
    }

    /** The line of the statement that {@link #offset()} is on. */
    int line()
    {
        return PostgresStatementSplitter.lineOf(sql, offset());
    }

    /** Where the next token starts in the statement, or where the last one ends. */
    int offset()
    {
        if (!done()) {
            return tokens.get(next).start();
        }
        return tokens.isEmpty() ? 0 : tokens.getLast().end();
    }

    SyntaxException fail(String message)
    {
        return new SyntaxException(message + ", got " + (done() ? "the end" : tokens.get(next).text()), offset());
    }

    private static List<Token> tokenize(String sql)
    {
        List<Token> tokens = new ArrayList<>();
        int start = 0;
        while (start < sql.length()) {
            char ch = sql.charAt(start);
            if (Character.isWhitespace(ch)) {
                start++;
                continue;
            }
            Type type;
            int end;
            int endOfBody = endOfBody(sql, start);
            if (endOfBody >= 0) {
                type = Type.BODY;
                end = endOfBody;
            } else if (ch == '\'' || ch == '"') {
                type = ch == '"' ? Type.QUOTED_IDENTIFIER : Type.STRING;
                end = endOfQuoted(sql, start);
            } else if (isWordCharacter(ch)) {
                type = Type.WORD;
                end = start;
                while (end < sql.length() && isWordCharacter(sql.charAt(end))) {
                    end++;
                }
            } else {
                type = Type.SYMBOL;
                end = start + 1;
            }
            tokens.add(new Token(type, sql.substring(start, end), start, end));
            start = end;
        }
        return List.copyOf(tokens);
    }

    /**
     * Where the quoted text that starts at {@code start} ends, after its closing quote. A doubled quote inside does not end it.
     *
     * @throws SyntaxException when it does not end
     */
    static int endOfQuoted(String sql, int start)
    {
        char quote = sql.charAt(start);
        int close = sql.indexOf(quote, start + 1);
        while (close >= 0 && close + 1 < sql.length() && sql.charAt(close + 1) == quote) {
            close = sql.indexOf(quote, close + 2);
        }
        if (close < 0) {
            throw new SyntaxException("the " + quote + " here is not closed", start);
        }
        return close + 1;
    }

    /**
     * Where the body of a routine that starts at {@code start} ends, or -1 when none starts there. A body is what stands between two equal dollar quotes,
     * such as {@code $function$}, or between two equal comments with one in it, such as <code>/*$body$*&#47;</code>, which the dumper puts around a body that
     * PostgreSQL does not print as a string. It does not matter what is between them.
     *
     * <p>Nothing else in a snapshot has a dollar outside quotes: PostgreSQL quotes a name with one.
     *
     * @throws SyntaxException when it does not end
     */
    static int endOfBody(String sql, int start)
    {
        char ch = sql.charAt(start);
        if ((ch != '$' && ch != '/') || (start > 0 && isWordCharacter(sql.charAt(start - 1)))) {
            return -1;
        }
        Matcher quote = BODY_QUOTE.matcher(sql).region(start, sql.length());
        if (!quote.lookingAt()) {
            return -1;
        }
        int close = sql.indexOf(quote.group(), quote.end());
        if (close < 0) {
            throw new SyntaxException("the " + quote.group() + " here is not closed", start);
        }
        return close + quote.group().length();
    }

    /** Where the first comment outside quotes starts in text whose quotes are all closed, or -1. */
    static int commentIn(String sql)
    {
        int at = 0;
        while (at < sql.length()) {
            char ch = sql.charAt(at);
            if (sql.startsWith("--", at) || sql.startsWith("/*", at)) {
                return at;
            }
            at = ch == '\'' || ch == '"' ? endOfQuoted(sql, at) : at + 1;
        }
        return -1;
    }

    private static boolean isWordCharacter(char ch)
    {
        return Character.isLetterOrDigit(ch) || ch == '_' || ch == '$';
    }

    private static String unquote(String text, String quote)
    {
        return text.substring(1, text.length() - 1).replace(quote + quote, quote);
    }

    private String unescape(String value)
    {
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch != '\\') {
                result.append(ch);
                continue;
            }
            char escaped = ++i < value.length() ? value.charAt(i) : ' ';
            switch (escaped) {
                case '\\' -> result.append('\\');
                case 'r' -> result.append('\r');
                default -> throw fail("unknown escape \\" + escaped + " in the string before this");
            }
        }
        return result.toString();
    }
}
