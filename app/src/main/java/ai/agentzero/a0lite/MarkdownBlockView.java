package ai.agentzero.a0lite;

import android.content.Context;
import android.widget.LinearLayout;

/** A streamed assistant markdown reply that can contain nested horizontally scrollable tables. */
final class MarkdownBlockView extends LinearLayout {
    private final float fontSize;
    private final StringBuilder source = new StringBuilder();

    MarkdownBlockView(Context context, float fontSize) {
        super(context);
        this.fontSize = fontSize;
        setOrientation(VERTICAL);
        setContentDescription("Assistant response");
    }

    void append(String chunk) {
        if (chunk == null || chunk.isEmpty()) {
            return;
        }
        source.append(chunk);
        Md.renderDocument(getContext(), this, fontSize, source.toString());
    }
}
