package com.voicerecorder.app;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;

import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

public class PinActivity extends AppCompatActivity {

    public static final String MODE_SET = "set";
    public static final String MODE_VERIFY = "verify";
    public static final String MODE_CHANGE_VERIFY = "change_verify";
    public static final String MODE_CHANGE_NEW = "change_new";
    public static final String MODE_CHANGE_CONFIRM = "change_confirm";

    private String mode;
    private String newPinForConfirm;
    private StringBuilder pin = new StringBuilder();
    private TextView tvTitle, tvError;
    private View[] dots = new View[4];

    private int failedAttempts = 0;
    private boolean lockedOut = false;
    private android.os.CountDownTimer lockoutTimer;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_pin);

        if (getSupportActionBar() != null) getSupportActionBar().hide();

        mode = getIntent().getStringExtra("mode");
        newPinForConfirm = getIntent().getStringExtra("new_pin");
        if (mode == null) mode = MODE_VERIFY;

        tvTitle = findViewById(R.id.tvPinTitle);
        tvError = findViewById(R.id.tvPinError);
        dots[0] = findViewById(R.id.dot1);
        dots[1] = findViewById(R.id.dot2);
        dots[2] = findViewById(R.id.dot3);
        dots[3] = findViewById(R.id.dot4);

        switch (mode) {
            case MODE_SET: tvTitle.setText("Set Admin PIN"); break;
            case MODE_VERIFY: tvTitle.setText("Enter PIN"); break;
            case MODE_CHANGE_VERIFY: tvTitle.setText("Current PIN"); break;
            case MODE_CHANGE_NEW: tvTitle.setText("New PIN"); break;
            case MODE_CHANGE_CONFIRM: tvTitle.setText("Confirm PIN"); break;
        }

        int[] btnIds = {R.id.btn0, R.id.btn1, R.id.btn2, R.id.btn3, R.id.btn4,
                R.id.btn5, R.id.btn6, R.id.btn7, R.id.btn8, R.id.btn9};
        for (int i = 0; i < btnIds.length; i++) {
            int digit = i;
            findViewById(btnIds[i]).setOnClickListener(v -> onDigit(String.valueOf(digit)));
        }
        findViewById(R.id.btnBackspace).setOnClickListener(v -> onBackspace());
    }

    private void onDigit(String d) {
        if (lockedOut || pin.length() >= 4) return;
        pin.append(d);
        updateDots();
        tvError.setVisibility(View.GONE);

        if (pin.length() == 4) {
            new Handler(Looper.getMainLooper()).postDelayed(this::onPinComplete, 200);
        }
    }

    private void onBackspace() {
        if (pin.length() > 0) {
            pin.deleteCharAt(pin.length() - 1);
            updateDots();
        }
    }

    private void updateDots() {
        for (int i = 0; i < 4; i++) {
            dots[i].setBackgroundResource(i < pin.length()
                    ? R.drawable.pin_dot_filled : R.drawable.pin_dot_empty);
        }
    }

    private void onPinComplete() {
        String entered = pin.toString();

        switch (mode) {
            case MODE_SET:
                // Save new master PIN
                FirebaseDatabase.getInstance().getReference("admin/pin_hash")
                        .setValue(hashPin(entered));
                Toast.makeText(this, "Master PIN set!", Toast.LENGTH_SHORT).show();
                AdminSession.get().setAuthenticated(true);
                setResult(RESULT_OK);
                finish();
                break;

            case MODE_VERIFY:
                FirebaseDatabase.getInstance().getReference("admin/pin_hash")
                        .addListenerForSingleValueEvent(new ValueEventListener() {
                            @Override
                            public void onDataChange(@NonNull DataSnapshot snapshot) {
                                String saved = snapshot.getValue(String.class);
                                if (saved != null && hashPin(entered).equals(saved)) {
                                    AdminSession.get().setAuthenticated(true);
                                    setResult(RESULT_OK);
                                    finish();
                                } else {
                                    showError("Wrong PIN");
                                }
                            }

                            @Override
                            public void onCancelled(@NonNull DatabaseError error) {
                                showError("Connection failed");
                            }
                        });
                break;

            case MODE_CHANGE_VERIFY:
                FirebaseDatabase.getInstance().getReference("admin/pin_hash")
                        .addListenerForSingleValueEvent(new ValueEventListener() {
                            @Override
                            public void onDataChange(@NonNull DataSnapshot snapshot) {
                                String saved = snapshot.getValue(String.class);
                                if (saved != null && hashPin(entered).equals(saved)) {
                                    Intent intent = new Intent(PinActivity.this, PinActivity.class);
                                    intent.putExtra("mode", MODE_CHANGE_NEW);
                                    startActivityForResult(intent, 100);
                                } else {
                                    showError("Wrong PIN");
                                }
                            }

                            @Override
                            public void onCancelled(@NonNull DatabaseError error) {
                                showError("Connection failed");
                            }
                        });
                break;

            case MODE_CHANGE_NEW:
                Intent confirmIntent = new Intent(this, PinActivity.class);
                confirmIntent.putExtra("mode", MODE_CHANGE_CONFIRM);
                confirmIntent.putExtra("new_pin", entered);
                startActivityForResult(confirmIntent, 100);
                break;

            case MODE_CHANGE_CONFIRM:
                if (entered.equals(newPinForConfirm)) {
                    FirebaseDatabase.getInstance().getReference("admin/pin_hash")
                            .setValue(hashPin(entered));
                    Toast.makeText(this, "PIN changed!", Toast.LENGTH_SHORT).show();
                    setResult(RESULT_OK);
                    finish();
                } else {
                    showError("PINs don't match");
                }
                break;
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == 100) {
            setResult(resultCode);
            finish();
        }
    }

    private void showError(String msg) {
        pin.setLength(0);
        updateDots();

        if (mode.equals(MODE_VERIFY) || mode.equals(MODE_CHANGE_VERIFY)) {
            failedAttempts++;
            if (failedAttempts >= 5) {
                startLockout();
                return;
            }
            msg += " (" + (5 - failedAttempts) + " attempts left)";
        }

        tvError.setText(msg);
        tvError.setVisibility(View.VISIBLE);

        View dotsContainer = (View) dots[0].getParent();
        dotsContainer.animate().translationX(10).setDuration(50)
                .withEndAction(() -> dotsContainer.animate().translationX(-10).setDuration(50)
                        .withEndAction(() -> dotsContainer.animate().translationX(0).setDuration(50)));
    }

    private void startLockout() {
        lockedOut = true;
        if (lockoutTimer != null) lockoutTimer.cancel();
        lockoutTimer = new android.os.CountDownTimer(30000, 1000) {
            @Override
            public void onTick(long millisLeft) {
                tvError.setText("Too many attempts. Wait " + (millisLeft / 1000) + "s");
                tvError.setVisibility(View.VISIBLE);
            }

            @Override
            public void onFinish() {
                lockedOut = false;
                failedAttempts = 0;
                tvError.setVisibility(View.GONE);
            }
        }.start();
    }

    private String hashPin(String pin) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(pin.getBytes());
            StringBuilder sb = new StringBuilder();
            for (byte b : hash) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            return pin;
        }
    }

    @Override
    public void onBackPressed() {
        setResult(RESULT_CANCELED);
        finish();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (lockoutTimer != null) lockoutTimer.cancel();
    }
}
