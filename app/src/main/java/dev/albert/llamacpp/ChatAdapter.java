package dev.albert.llamacpp;

import android.content.Context;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.util.List;

/** Renders the lltalk-style message bubbles. */
final class ChatAdapter extends RecyclerView.Adapter<ChatAdapter.Holder> {

    private final List<ChatMessage> messages;
    private final int maxBubbleWidth;
    private final int muted;
    private final int red;

    ChatAdapter(Context context, List<ChatMessage> messages) {
        this.messages = messages;
        int screen = context.getResources().getDisplayMetrics().widthPixels;
        int min = dp(context, 220);
        this.maxBubbleWidth = Math.max(min, screen - dp(context, 72));
        this.muted = context.getColor(R.color.text_muted);
        this.red = context.getColor(R.color.red);
        setHasStableIds(true);
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_message, parent, false);
        return new Holder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        ChatMessage message = messages.get(position);
        boolean system = message.role == ChatMessage.SYSTEM;

        holder.bubble.setVisibility(system ? View.GONE : View.VISIBLE);
        holder.systemText.setVisibility(system ? View.VISIBLE : View.GONE);

        if (system) {
            holder.systemText.setText(message.content);
            holder.systemText.setTextColor(message.error ? red : muted);
            return;
        }

        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) holder.bubble.getLayoutParams();
        params.gravity = message.role == ChatMessage.USER ? Gravity.END : Gravity.START;
        holder.bubble.setLayoutParams(params);

        holder.bubble.setBackgroundResource(message.role == ChatMessage.USER
                ? R.drawable.bg_bubble_user : R.drawable.bg_bubble_assistant);

        holder.reasoningText.setMaxWidth(maxBubbleWidth);
        holder.contentText.setMaxWidth(maxBubbleWidth);

        boolean showReasoning = message.role == ChatMessage.ASSISTANT
                && !message.reasoning.isEmpty();
        holder.reasoningText.setVisibility(showReasoning ? View.VISIBLE : View.GONE);
        holder.reasoningText.setText(message.reasoning);

        boolean showThinking = message.role == ChatMessage.ASSISTANT
                && message.streaming
                && message.content.isEmpty()
                && message.reasoning.isEmpty();
        holder.thinkingRow.setVisibility(showThinking ? View.VISIBLE : View.GONE);

        boolean showContent = !message.content.isEmpty() || !message.streaming;
        holder.contentText.setVisibility(showContent ? View.VISIBLE : View.GONE);
        holder.contentText.setText(message.content);
        holder.contentText.setTextColor(message.error ? red : holder.textColor);
    }

    @Override
    public int getItemCount() {
        return messages.size();
    }

    @Override
    public long getItemId(int position) {
        return messages.get(position).id;
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final LinearLayout bubble;
        final TextView reasoningText;
        final LinearLayout thinkingRow;
        final TextView contentText;
        final TextView systemText;
        final int textColor;

        Holder(@NonNull View itemView) {
            super(itemView);
            bubble = itemView.findViewById(R.id.bubble);
            reasoningText = itemView.findViewById(R.id.reasoningText);
            thinkingRow = itemView.findViewById(R.id.thinkingRow);
            contentText = itemView.findViewById(R.id.contentText);
            systemText = itemView.findViewById(R.id.systemText);
            textColor = itemView.getContext().getColor(R.color.text);
        }
    }
}
