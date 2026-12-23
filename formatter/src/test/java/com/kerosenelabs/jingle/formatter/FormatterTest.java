package com.kerosenelabs.jingle.formatter;

import com.kerosenelabs.jingle.Program;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Tests canonical Jingle source formatting, idempotence, and syntax preservation in {@link Formatter}. */
class FormatterTest {

    /** Verifies indentation, whitespace, comments, and CRLF line endings are normalized idempotently into valid executable Jingle. */
    @Test
    void normalizesIndentationSpacingCommentsAndLineEndings() {
        String messy = """


                \tendpoint   GET   "/hello/{who}"   # greet
                \t\tallow  public
                \t\taccepts  who  as  Text  from  path


                \t\tif  who  is  "Ada"   and   not  (  false  or  false  )
                \t\t\treturn  {  "msg" : "hi, " + who ,  "list" : [ 1 , 2 ]  as  List  of  Number  }  with  200
                \t\telse
                \t\t\treturn  {}  with  404


                """.replace("\n", "\r\n");

        String expected = """
                endpoint GET "/hello/{who}" # greet
                    allow public
                    accepts who as Text from path

                    if who is "Ada" and not (false or false)
                        return {"msg": "hi, " + who, "list": [1, 2] as List of Number} with 200
                    else
                        return {} with 404
                """;

        String formatted = Formatter.format(messy);
        assertEquals(expected, formatted);
        // Formatting must be idempotent.
        assertEquals(formatted, Formatter.format(formatted));
        // Formatted output must remain valid Jingle.
        assertEquals(200, Program.parse(formatted).evaluate("/api/hello/Ada").response().status());
    }

    /** Verifies empty/whitespace-only files collapse to empty output while string literal contents remain untouched and calls tighten spacing. */
    @Test
    void preservesStringsFunctionCallsAndEmptyFiles() {
        assertEquals("", Formatter.format(""));
        assertEquals("", Formatter.format("   \n\t\n"));
        String source = """
                function greet returns Text
                  accepts name as Text
                  return  "hello,   (world)  :  "  +  name
                endpoint GET "/g"
                  allow public
                  accepts name as Text from query
                  return {"m": greet( name )} with 200
                """;
        String expected = """
                function greet returns Text
                    accepts name as Text
                    return "hello,   (world)  :  " + name
                endpoint GET "/g"
                    allow public
                    accepts name as Text from query
                    return {"m": greet(name)} with 200
                """;
        assertEquals(expected, Formatter.format(source));
    }

    /** Verifies {@code Result} and {@code Optional} constructors format without spaces before opening parentheses and remain idempotent. */
    @Test
    void formatsResultAndOptionalConstructorsWithoutExtraSpaces() {
        String source = """
                function wrap returns Result of Optional of Number or Text
                    accepts ok as Boolean
                    if ( ok )
                        return success ( present ( 42 ) )
                    else
                        return failure ( "nope" )
                """;
        String expected = """
                function wrap returns Result of Optional of Number or Text
                    accepts ok as Boolean
                    if (ok)
                        return success(present(42))
                    else
                        return failure("nope")
                """;
        assertEquals(expected, Formatter.format(source));
        assertEquals(expected, Formatter.format(expected));
    }
}
