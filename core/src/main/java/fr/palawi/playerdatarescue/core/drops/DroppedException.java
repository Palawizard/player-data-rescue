package fr.palawi.playerdatarescue.core.drops;

/** Stands for a drop that threw nothing: only the reason is known, so there is no stack trace. */
public final class DroppedException extends Exception {
    private static final long serialVersionUID = 1L;
    private static final int MAX_LENGTH = 500;

    public DroppedException(String reason) {
        super(reason.length() <= MAX_LENGTH ? reason : reason.substring(0, MAX_LENGTH) + "...", null, false, false);
    }
}
