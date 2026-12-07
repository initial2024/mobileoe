package app.mobilemoe.chat.tokens;

/** One message as it will be sent to the model. */
public final class Turn {
    public final boolean user;
    public final String text;
    /** The attachment block that goes with this message ("" if none), already shortened to its budget. */
    public final String attachments;

    public Turn(boolean user, String text, String attachments) {
        this.user = user;
        this.text = text == null ? "" : text;
        this.attachments = attachments == null ? "" : attachments;
    }
}
