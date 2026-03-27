package com.voicerecorder.app;

import android.Manifest;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import java.util.Locale;

public class LocationActivity extends AppCompatActivity implements LocationListener {

    private static final int PERM_CODE = 300;
    private TextView tvLocation;
    private LocationManager locationManager;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_location);
        setTitle("📍 Location");

        tvLocation = findViewById(R.id.tvLocation);
        Button btnGet = findViewById(R.id.btnGetLocation);
        locationManager = (LocationManager) getSystemService(LOCATION_SERVICE);

        btnGet.setOnClickListener(v -> {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                    == PackageManager.PERMISSION_GRANTED) {
                requestLocation();
            } else {
                ActivityCompat.requestPermissions(this,
                        new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, PERM_CODE);
            }
        });
    }

    private void requestLocation() {
        tvLocation.setText("Fetching location...");
        try {
            locationManager.requestSingleUpdate(LocationManager.GPS_PROVIDER, this, null);
        } catch (SecurityException e) {
            tvLocation.setText("Permission denied");
        }
    }

    @Override
    public void onLocationChanged(@NonNull Location loc) {
        tvLocation.setText(String.format(Locale.getDefault(),
                "Latitude: %.6f\nLongitude: %.6f\nAccuracy: %.1f m",
                loc.getLatitude(), loc.getLongitude(), loc.getAccuracy()));
    }

    @Override
    public void onRequestPermissionsResult(int code, @NonNull String[] perms, @NonNull int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (code == PERM_CODE && results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            requestLocation();
        } else {
            Toast.makeText(this, "Location permission required", Toast.LENGTH_SHORT).show();
        }
    }
}
