package com.voicerecorder.app;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class CapturedPhotosActivity extends AppCompatActivity {

    private List<File> photos = new ArrayList<>();
    private RecyclerView.Adapter<?> adapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_captured_photos);
        setTitle("📸 Captures");

        RecyclerView rv = findViewById(R.id.rvCapturedPhotos);
        rv.setLayoutManager(new GridLayoutManager(this, 3));

        adapter = new RecyclerView.Adapter<VH>() {
            @NonNull
            @Override
            public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
                View v = LayoutInflater.from(parent.getContext())
                        .inflate(R.layout.item_captured_photo, parent, false);
                return new VH(v);
            }

            @Override
            public void onBindViewHolder(@NonNull VH h, int pos) {
                File file = photos.get(pos);
                boolean isVideo = file.getName().endsWith(".mp4");

                if (isVideo) {
                    // Show video thumbnail with play icon
                    try {
                        android.media.MediaMetadataRetriever retriever = new android.media.MediaMetadataRetriever();
                        retriever.setDataSource(file.getAbsolutePath());
                        android.graphics.Bitmap thumb = retriever.getFrameAtTime();
                        h.ivPhoto.setImageBitmap(thumb);
                        retriever.release();
                    } catch (Exception e) {
                        h.ivPhoto.setImageResource(android.R.drawable.ic_media_play);
                    }
                } else {
                    h.ivPhoto.setImageBitmap(BitmapFactory.decodeFile(file.getAbsolutePath()));
                }

                String label = (isVideo ? "🎬 " : "") +
                        new SimpleDateFormat("MM/dd HH:mm", Locale.getDefault())
                                .format(new Date(file.lastModified()));
                h.tvTime.setText(label);

                h.itemView.setOnClickListener(v -> {
                    if (isVideo) {
                        // Play video
                        try {
                            android.net.Uri uri = androidx.core.content.FileProvider.getUriForFile(
                                    CapturedPhotosActivity.this,
                                    getPackageName() + ".fileprovider", file);
                            Intent playIntent = new Intent(Intent.ACTION_VIEW);
                            playIntent.setDataAndType(uri, "video/mp4");
                            playIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                            startActivity(playIntent);
                        } catch (Exception e) {
                            Toast.makeText(CapturedPhotosActivity.this, "Cannot play video", Toast.LENGTH_SHORT).show();
                        }
                    } else {
                        // Show photo full screen
                        ImageView fullImg = new ImageView(CapturedPhotosActivity.this);
                        fullImg.setImageBitmap(BitmapFactory.decodeFile(file.getAbsolutePath()));
                        fullImg.setScaleType(ImageView.ScaleType.FIT_CENTER);
                        fullImg.setBackgroundColor(0xFF000000);
                        new AlertDialog.Builder(CapturedPhotosActivity.this)
                                .setView(fullImg)
                                .setPositiveButton("Close", null)
                                .setNegativeButton("Delete", (d, w) -> {
                                    file.delete();
                                    loadPhotos();
                                })
                                .show();
                    }
                });

                h.itemView.setOnLongClickListener(v -> {
                    new AlertDialog.Builder(CapturedPhotosActivity.this)
                            .setTitle("Delete?")
                            .setPositiveButton("Delete", (d, w) -> {
                                file.delete();
                                loadPhotos();
                                Toast.makeText(CapturedPhotosActivity.this, "Deleted", Toast.LENGTH_SHORT).show();
                            })
                            .setNegativeButton("Cancel", null)
                            .show();
                    return true;
                });
            }

            @Override
            public int getItemCount() { return photos.size(); }
        };
        rv.setAdapter(adapter);

        findViewById(R.id.btnDeleteAll).setOnClickListener(v -> {
            new AlertDialog.Builder(this)
                    .setTitle("Delete all captures?")
                    .setPositiveButton("Delete All", (d, w) -> {
                        for (File f : photos) f.delete();
                        loadPhotos();
                        Toast.makeText(this, "All deleted", Toast.LENGTH_SHORT).show();
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
        });

        loadPhotos();
    }

    private void loadPhotos() {
        photos.clear();
        File dir = new File(getFilesDir(), "captures");
        if (dir.exists()) {
            File[] files = dir.listFiles((d, name) -> name.endsWith(".jpg") || name.endsWith(".mp4"));
            if (files != null) {
                photos.addAll(Arrays.asList(files));
                Collections.sort(photos, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
            }
        }
        adapter.notifyDataSetChanged();
        findViewById(R.id.tvEmpty).setVisibility(photos.isEmpty() ? View.VISIBLE : View.GONE);
    }

    static class VH extends RecyclerView.ViewHolder {
        ImageView ivPhoto;
        TextView tvTime;
        VH(View v) {
            super(v);
            ivPhoto = v.findViewById(R.id.ivCapturedPhoto);
            tvTime = v.findViewById(R.id.tvCapturedTime);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        AdminSession.get().onAdminScreenResumed();
        if (!AdminSession.get().isAuthenticated()) finish();
        loadPhotos();
    }

    @Override
    protected void onPause() {
        super.onPause();
        AdminSession.get().onAdminScreenPaused();
    }
}
