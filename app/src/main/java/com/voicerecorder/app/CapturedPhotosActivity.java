package com.voicerecorder.app;

import android.app.AlertDialog;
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
        setTitle("📸 Captured Photos");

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
                h.ivPhoto.setImageBitmap(BitmapFactory.decodeFile(file.getAbsolutePath()));
                h.tvTime.setText(new SimpleDateFormat("MM/dd HH:mm", Locale.getDefault())
                        .format(new Date(file.lastModified())));

                // Tap to view full screen
                h.itemView.setOnClickListener(v -> {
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
                });

                // Long press to delete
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
            File[] files = dir.listFiles((d, name) -> name.endsWith(".jpg"));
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
