package com.example.soundshare;

import android.content.Context;
import android.graphics.Typeface;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.core.content.res.ResourcesCompat;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.List;

public class SyncedLyricsAdapter extends RecyclerView.Adapter<SyncedLyricsAdapter.LyricViewHolder> {
    private final List<LyricsHelper.LyricLine> lines = new ArrayList<>();
    private int activeIndex = -1;

    public void setLines(List<LyricsHelper.LyricLine> newLines) {
        lines.clear();
        if (newLines != null) lines.addAll(newLines);
        activeIndex = -1;
        notifyDataSetChanged();
    }

    public boolean updateActiveIndex(int newIndex, RecyclerView rv) {
        if (newIndex == activeIndex) return false;
        int prev = activeIndex;
        activeIndex = newIndex;
        if (prev >= 0 && prev < lines.size()) notifyItemChanged(prev);
        if (activeIndex >= 0 && activeIndex < lines.size()) {
            notifyItemChanged(activeIndex);
            if (rv != null) {
                rv.smoothScrollToPosition(activeIndex);
            }
        }
        return true;
    }

    @NonNull
    @Override
    public LyricViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_synced_lyric, parent, false);
        return new LyricViewHolder(v);
    }

    @Override
    public void onBindViewHolder(@NonNull LyricViewHolder holder, int position) {
        LyricsHelper.LyricLine item = lines.get(position);
        Context ctx = holder.itemView.getContext();
        holder.tvText.setText(item.text);

        if (position == activeIndex) {
            holder.tvText.setTextColor(ContextCompat.getColor(ctx, R.color.ss_accent_teal_text));
            holder.tvText.setTextSize(16f);
            Typeface semi = ResourcesCompat.getFont(ctx, R.font.figtree_semibold);
            holder.tvText.setTypeface(semi != null ? semi : Typeface.DEFAULT_BOLD);
            holder.tvText.setAlpha(1.0f);
        } else {
            holder.tvText.setTextColor(ContextCompat.getColor(ctx, R.color.ss_text_body));
            holder.tvText.setTextSize(14f);
            Typeface med = ResourcesCompat.getFont(ctx, R.font.figtree_medium);
            holder.tvText.setTypeface(med != null ? med : Typeface.DEFAULT);
            holder.tvText.setAlpha(1.0f);
        }
    }

    @Override
    public int getItemCount() {
        return lines.size();
    }

    static class LyricViewHolder extends RecyclerView.ViewHolder {
        final TextView tvText;

        LyricViewHolder(View itemView) {
            super(itemView);
            tvText = itemView.findViewById(R.id.tvLyricLineText);
        }
    }
}
