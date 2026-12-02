package io.github.wuhanhao456.wayfellow.forge.model;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class MolangTest {
    private static final class TestScope implements Molang.Scope {
        final Map<String, Double> queries = new HashMap<>();
        final Map<String, Double> variables = new HashMap<>();

        @Override
        public double query(String name, double[] args) {
            if (name.equals("query.sum")) {
                double total = 0;
                for (double arg : args) total += arg;
                return total;
            }
            return queries.getOrDefault(name, 0.0);
        }

        @Override
        public double variable(String name) {
            return variables.getOrDefault(name, 0.0);
        }

        @Override
        public void setVariable(String name, double value) {
            variables.put(name, value);
        }
    }

    private static double eval(String source) throws Molang.MolangException {
        return Molang.parse(source).eval(new TestScope());
    }

    @Test
    void arithmeticFollowsPrecedence() throws Exception {
        assertEquals(7, eval("1 + 2 * 3"), 1e-9);
        assertEquals(9, eval("(1 + 2) * 3"), 1e-9);
        assertEquals(-4, eval("-2 * 2"), 1e-9);
        assertEquals(0.5, eval(".5"), 1e-9);
        assertEquals(2, eval("1.0f + 1"), 1e-9);
        assertEquals(0, eval("1 / 0"), 1e-9);
    }

    @Test
    void mathUsesDegreesLikeBedrock() throws Exception {
        assertEquals(1, eval("math.sin(90)"), 1e-9);
        assertEquals(-1, eval("Math.cos(180)"), 1e-9);
        assertEquals(45, eval("math.atan2(1, 1)"), 1e-9);
        assertEquals(2, eval("math.clamp(5, 0, 2)"), 1e-9);
        assertEquals(5, eval("math.lerp(0, 10, 0.5)"), 1e-9);
        assertEquals(Math.PI, eval("math.pi"), 1e-9);
        assertEquals(0, eval("math.unknown_function(3)"), 1e-9);
    }

    @Test
    void logicAndConditionals() throws Exception {
        assertEquals(1, eval("1 < 2 && 3 >= 3"), 1e-9);
        assertEquals(0, eval("!1 || 0"), 1e-9);
        assertEquals(5, eval("0 ? 1 : 5"), 1e-9);
        assertEquals(0, eval("0 ? 1"), 1e-9);
        assertEquals(3, eval("0 ?? 3"), 1e-9);
        assertEquals(1, eval("'idle' == 'idle'"), 1e-9);
        assertEquals(0, eval("'idle' == 'walk'"), 1e-9);
    }

    @Test
    void queriesVariablesAndStatements() throws Exception {
        TestScope scope = new TestScope();
        scope.queries.put("query.ground_speed", 4.0);
        scope.queries.put("ysm.head_yaw", 30.0);
        assertEquals(8, Molang.parse("q.ground_speed * 2").eval(scope), 1e-9);
        assertEquals(30, Molang.parse("ysm.head_yaw").eval(scope), 1e-9);
        assertEquals(6, Molang.parse("query.sum(1, 2, 3)").eval(scope), 1e-9);
        assertEquals(12, Molang.parse("v.a = 3; t.b = v.a * 4; return t.b;").eval(scope), 1e-9);
        assertEquals(3, scope.variables.get("variable.a"), 1e-9);
        assertEquals(0, Molang.parse("v.c = 1; v.c + 1;").eval(scope), 1e-9);
        assertEquals(4, Molang.parse("variable.a + 1").eval(scope), 1e-9);
    }

    @Test
    void unsupportedOrBrokenInputIsSafe() {
        assertEquals(0, Molang.parseOrZero("1 +").eval(new TestScope()), 1e-9);
        assertEquals(0, Molang.parseOrZero("loop(3, {v.x = 1;})").eval(new TestScope()), 1e-9);
        assertThrows(Molang.MolangException.class, () -> Molang.parse("1 $ 2"));
        assertThrows(Molang.MolangException.class, () -> Molang.parse("(".repeat(200) + "1" + ")".repeat(200)));
        assertTrue(Molang.parseOrZero("math.sqrt(-1)").eval(new TestScope()) == 0);
    }

    @Test
    void constantsAreFolded() throws Exception {
        assertTrue(Molang.parse("2 * math.sin(90) + 1").isConstant());
    }
}
