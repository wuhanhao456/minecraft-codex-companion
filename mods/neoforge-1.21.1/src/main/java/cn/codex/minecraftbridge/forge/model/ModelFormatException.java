package cn.codex.minecraftbridge.forge.model;

/** A model package that cannot be used; the message is shown to the player. */
public final class ModelFormatException extends Exception {
    public ModelFormatException(String message) {
        super(message);
    }
}
