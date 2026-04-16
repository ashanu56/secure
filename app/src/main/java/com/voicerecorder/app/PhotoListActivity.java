package com.voicerecorder.app;

import android.content.ContentValues;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class PhotoListActivity extends AppCompatActivity {

    private DatabaseReference photosRef;
    private DatabaseReference deviceRef;
    private final List<DataSnapshot> photoSnapshots = new ArrayList<>();
    private RecyclerView.Adapter<?> adapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_photo_list);

        String deviceId = getIntent().getStringExtra("device_id");
        if (deviceId == null) { finish(); return; }

        photosRef = FirebaseDatabase.getInstance().getReference("devices/" + deviceId + "/photos");
        deviceRef = FirebaseDatabase.getInstance().getReference("devices/" + deviceId);

        // Capture buttons
        findViewById(R.id.btnCaptureFront).setOnClickListener(v -> {
            deviceRef.child("command").setValue("capture_front");
            Toast.makeText(this, "Capturing front camera...", Toast.LENGTH_SHORT).show();
        });
        findViewById(R.id.btnCaptureBack).setOnClickListener(v -> {
            deviceRef.child("command").setValue("capture_back");
            Toast.makeText(this, "Capturing back camera...", Toast.LENGTH_SHORT).show();
        });

        // Delete all
        findViewById(R.id.btnDeleteAllPhotos).setOnClickListener(v ->
                new AlertDialog.Builder(this)
                        .setTitle("Delete All Photos")
                        .setMessage("Remove all captured photos?")
                        .setPositiveButton("Delete", (d, w) -> {
                            photosRef.removeValue();
                            Toast.makeText(this, "All photos deleted", Toast.LENGTH_SHORT).show();
                        })
                        .setNegativeButton("Cancel", null)
                        .show());

        RecyclerView rv = findViewById(R.id.rvPhotos);
        rv.setLayoutManager(new GridLayoutManager(this, 2));

        adapter = new RecyclerView.Adapter<PhotoVH>() {
            @NonNull
            @Override
            public PhotoVH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
                View v = LayoutInflater.from(parent.getContext())
                        .inflate(R.layout.item_photo, parent, false);
                return new PhotoVH(v);
            }

            @Override
            public void onBindViewHolder(@NonNull PhotoVH h, int pos) {
                DataSnapshot snap = photoSnapshots.get(pos);
                String data = snap.child("data").getValue(String.class);
                String camera = snap.child("camera").getValue(String.class);
                Long ts = snap.child("timestamp").getValue(Long.class);

                String time = ts != null ?
                        new SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(new Date(ts)) : "";
                h.tvInfo.setText((camera != null ? camera : "") + " • " + time);

                Bitmap bmp = null;
                if (data != null) {
                    try {
                        byte[] bytes = Base64.decode(data, Base64.NO_WRAP);
                        bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                        h.ivPhoto.setImageBitmap(bmp);
                    } catch (Exception e) {
                        h.ivPhoto.setImageResource(android.R.drawable.ic_menu_report_image);
                    }
                }

                Bitmap finalBmp = bmp;
                h.btnSave.setOnClickListener(v -> {
                    if (finalBmp != null) {
                        saveToGallery(finalBmp, camera, ts);
                    }
                });

                h.btnDelete.setOnClickListener(v -> {
                    String key = snap.getKey();
                    if (key != null) {
                        photosRef.child(key).removeValue();
                        Toast.makeText(PhotoListActivity.this, "Deleted", Toast.LENGTH_SHORT).show();
                    }
                });
            }

            @Override
            public int getItemCount() { return photoSnapshots.size(); }
        };
        rv.setAdapter(adapter);

        listenPhotos();
    }

    private void listenPhotos() {
        photosRef.addValueEventListener(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                photoSnapshots.clear();
                for (DataSnapshot child : snapshot.getChildren()) {
                    photoSnapshots.add(0, child); // newest first
                }
                adapter.notifyDataSetChanged();
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {}
        });
    }

    private void saveToGallery(Bitmap bmp, String camera, Long ts) {
        String fileName = "Secure_" + (camera != null ? camera : "photo") + "_" +
                (ts != null ? ts : System.currentTimeMillis()) + ".jpg";

        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.DISPLAY_NAME, fileName);
        values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
        values.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Secure");

        Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
        if (uri != null) {
            try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                bmp.compress(Bitmap.CompressFormat.JPEG, 90, out);
                Toast.makeText(this, "Saved to Gallery → Pictures/Secure", Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Toast.makeText(this, "Save failed", Toast.LENGTH_SHORT).show();
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        AdminSession.get().onAdminScreenResumed();
        if (!AdminSession.get().isAuthenticated()) finish();
    }

    @Override
    protected void onPause() {
        super.onPause();
        AdminSession.get().onAdminScreenPaused();
    }

    static class PhotoVH extends RecyclerView.ViewHolder {
        ImageView ivPhoto;
        TextView tvInfo;
        Button btnSave, btnDelete;
        PhotoVH(View v) {
            super(v);
            ivPhoto = v.findViewById(R.id.ivPhotoItem);
            tvInfo = v.findViewById(R.id.tvPhotoInfo);
            btnSave = v.findViewById(R.id.btnSavePhoto);
            btnDelete = v.findViewById(R.id.btnDeletePhoto);
        }
    }
}
