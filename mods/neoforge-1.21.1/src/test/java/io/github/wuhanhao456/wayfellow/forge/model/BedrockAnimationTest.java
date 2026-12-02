package io.github.wuhanhao456.wayfellow.forge.model;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class BedrockAnimationTest {
    private static final Molang.Scope EMPTY = new Molang.Scope() {
        @Override
        public double query(String name, double[] args) {
            return 0;
        }

        @Override
        public double variable(String name) {
            return 0;
        }

        @Override
        public void setVariable(String name, double value) {
        }
    };

    private static Map<String, BedrockAnimation> parse(String json) throws ModelFormatException {
        return BedrockAnimation.parseFile(JsonParser.parseString(json).getAsJsonObject());
    }

    private static double[] sample(BedrockAnimation.Channel channel, double time) {
        double[] out = new double[3];
        channel.sample(time, EMPTY, out);
        return out;
    }

    @Test
    void interpolatesLinearStepAndPrePost() throws Exception {
        BedrockAnimation animation = parse("""
            {"animations": {"a": {"loop": "hold_on_last_frame", "bones": {"Head": {
              "rotation": {"0": [0, 0, 0], "1": [10, 20, 30], "2": {"pre": [10, 20, 30], "post": [50, 0, 0]}},
              "position": {"0": {"post": [0, 0, 0], "lerp_mode": "step"}, "1": [4, 4, 4]},
              "scale": 2
            }}}}}
            """).get("a");
        assertEquals(BedrockAnimation.Loop.HOLD, animation.loop());
        assertEquals(2, animation.length(), 1e-9);
        BedrockAnimation.BoneTimeline head = animation.bones().get("head");
        assertEquals(5, sample(head.rotation(), 0.5)[0], 1e-9);
        assertEquals(15, sample(head.rotation(), 0.5)[2], 1e-9);
        assertEquals(50, sample(head.rotation(), 3)[0], 1e-9);
        assertEquals(0, sample(head.position(), 0.9)[0], 1e-9);
        assertEquals(4, sample(head.position(), 1.5)[1], 1e-9);
        assertEquals(2, sample(head.scale(), 0.3)[2], 1e-9);
    }

    @Test
    void catmullRomPassesThroughKeyframes() throws Exception {
        BedrockAnimation animation = parse("""
            {"animations": {"a": {"loop": true, "animation_length": 3, "bones": {"b": {"rotation": {
              "0": {"post": [0, 0, 0], "lerp_mode": "catmullrom"},
              "1": {"post": [10, 0, 0], "lerp_mode": "catmullrom"},
              "2": {"post": [0, 0, 0], "lerp_mode": "catmullrom"}
            }}}}}}
            """).get("a");
        BedrockAnimation.Channel rotation = animation.bones().get("b").rotation();
        assertEquals(10, sample(rotation, 1)[0], 1e-9);
        assertEquals(3, animation.length(), 1e-9);
        double mid = sample(rotation, 1.5)[0];
        assertEquals(true, mid > 5 && mid < 10);
    }

    @Test
    void molangChannelsAreEvaluated() throws Exception {
        BedrockAnimation animation = parse("""
            {"animations": {"a": {"bones": {"b": {"rotation": ["math.sin(90) * 7", "1 + 1", 0]}}}}}
            """).get("a");
        double[] value = sample(animation.bones().get("b").rotation(), 0);
        assertEquals(7, value[0], 1e-9);
        assertEquals(2, value[1], 1e-9);
        assertEquals(BedrockAnimation.Loop.ONCE, animation.loop());
    }
}
