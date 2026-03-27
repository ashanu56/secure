package com.voicerecorder.app;

import android.media.MediaPlayer;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.io.IOException;
import java.util.List;

public class RecordingAdapter extends RecyclerView.Adapter<RecordingAdapter.ViewHolder> {

    private final List<File> recordings;
    private MediaPlayer player;
    private int playingPosition = -1;

    public RecordingAdapter(List<File> recordings) {
        this.recordings = recordings;
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_recording, parent, false);
        return new ViewHolder(v);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        File file = recordings.get(position);
        holder.tvName.setText(file.getName());
        holder.btnPlay.setText(playingPosition == position ? "⏸" : "▶");

        holder.btnPlay.setOnClickListener(v -> {
            int pos = holder.getAdapterPosition();
            if (playingPosition == pos) {
                stopPlayback();
            } else {
                stopPlayback();
                try {
                    player = new MediaPlayer();
                    player.setDataSource(recordings.get(pos).getAbsolutePath());
                    player.prepare();
                    player.start();
                    playingPosition = pos;
                    notifyDataSetChanged();
                    player.setOnCompletionListener(mp -> {
                        stopPlayback();
                        notifyDataSetChanged();
                    });
                } catch (IOException e) {
                    e.printStackTrace();
                }
            }
        });

        holder.btnDelete.setOnClickListener(v -> {
            int pos = holder.getAdapterPosition();
            if (playingPosition == pos) stopPlayback();
            recordings.get(pos).delete();
            recordings.remove(pos);
            notifyItemRemoved(pos);
        });
    }

    @Override
    public int getItemCount() {
        return recordings.size();
    }

    public void stopPlayback() {
        if (player != null) {
            player.release();
            player = null;
        }
        playingPosition = -1;
    }

    static class ViewHolder extends RecyclerView.ViewHolder {
        TextView tvName;
        Button btnPlay, btnDelete;

        ViewHolder(View v) {
            super(v);
            tvName = v.findViewById(R.id.tvName);
            btnPlay = v.findViewById(R.id.btnPlay);
            btnDelete = v.findViewById(R.id.btnDelete);
        }
    }
}
