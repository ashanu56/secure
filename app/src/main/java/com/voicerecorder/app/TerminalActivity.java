package com.voicerecorder.app;

import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

import java.util.Map;
import java.util.TreeMap;

public class TerminalActivity extends AppCompatActivity {

    private String deviceId;
    private DatabaseReference deviceRef;
    private EditText etCommand;
    private TextView tvOutput;
    private ScrollView scrollView;
    private ValueEventListener resultListener;
    private LinearLayout customCommandsContainer;
    private SharedPreferences prefs;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_terminal);

        deviceId = getIntent().getStringExtra("device_id");
        if (deviceId == null) { finish(); return; }

        setTitle("Terminal - " + deviceId);

        deviceRef = FirebaseDatabase.getInstance().getReference("devices/" + deviceId);
        etCommand = findViewById(R.id.etCommand);
        tvOutput = findViewById(R.id.tvOutput);
        scrollView = findViewById(R.id.scrollOutput);
        customCommandsContainer = findViewById(R.id.customCommandsContainer);
        prefs = getSharedPreferences("terminal_commands", MODE_PRIVATE);

        Button btnRun = findViewById(R.id.btnRun);
        Button btnClear = findViewById(R.id.btnClear);
        Button btnSaveCmd = findViewById(R.id.btnSaveCmd);

        btnRun.setOnClickListener(v -> runCommand(etCommand.getText().toString().trim()));
        btnClear.setOnClickListener(v -> tvOutput.setText(""));

        btnSaveCmd.setOnClickListener(v -> {
            String cmd = etCommand.getText().toString().trim();
            if (cmd.isEmpty()) {
                Toast.makeText(this, "Type a command first", Toast.LENGTH_SHORT).show();
                return;
            }
            showSaveDialog(cmd);
        });

        // Toggle quick commands panel
        View commandsPanel = findViewById(R.id.commandsPanel);
        Button btnToggle = findViewById(R.id.btnToggleCommands);
        btnToggle.setOnClickListener(v -> {
            if (commandsPanel.getVisibility() == View.GONE) {
                commandsPanel.setVisibility(View.VISIBLE);
                btnToggle.setText("▲ Quick Commands");
            } else {
                commandsPanel.setVisibility(View.GONE);
                btnToggle.setText("▼ Quick Commands");
            }
        });

        // Toggle custom commands panel
        View customPanel = findViewById(R.id.customCommandsPanel);
        Button btnToggleCustom = findViewById(R.id.btnToggleCustom);
        btnToggleCustom.setOnClickListener(v -> {
            if (customPanel.getVisibility() == View.GONE) {
                customPanel.setVisibility(View.VISIBLE);
                btnToggleCustom.setText("▲ My Commands");
                loadCustomCommands();
            } else {
                customPanel.setVisibility(View.GONE);
                btnToggleCustom.setText("▼ My Commands");
            }
        });

        // Listen for shell results
        resultListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (!snapshot.exists()) return;
                String output = snapshot.child("output").getValue(String.class);
                Long exitCode = snapshot.child("exit_code").getValue(Long.class);
                if (output != null) {
                    appendOutput(output + "\n");
                    if (exitCode != null && exitCode != 0) {
                        appendOutput("[exit code: " + exitCode + "]\n");
                    }
                }
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {}
        };
        deviceRef.child("shell_result").addValueEventListener(resultListener);

        loadCustomCommands();
    }

    private void runCommand(String cmd) {
        if (cmd.isEmpty()) return;
        appendOutput("$ " + cmd + "\n");
        deviceRef.child("command").setValue("shell:" + cmd);
        etCommand.setText("");
    }

    public void onQuickCmd(android.view.View v) {
        String cmd = (String) v.getTag();
        if (cmd != null && !cmd.isEmpty()) {
            etCommand.setText(cmd);
            etCommand.setSelection(cmd.length());
        }
    }

    private void showSaveDialog(String cmd) {
        EditText input = new EditText(this);
        input.setHint("e.g. List WhatsApp files");
        input.setPadding(40, 20, 40, 20);

        new AlertDialog.Builder(this)
                .setTitle("Save Command")
                .setMessage("Give this command a name:")
                .setView(input)
                .setPositiveButton("Save", (d, w) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty()) name = cmd.substring(0, Math.min(cmd.length(), 30));
                    prefs.edit().putString("cmd_" + System.currentTimeMillis(), name + "||" + cmd).apply();
                    Toast.makeText(this, "Saved: " + name, Toast.LENGTH_SHORT).show();
                    loadCustomCommands();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void loadCustomCommands() {
        customCommandsContainer.removeAllViews();

        Map<String, ?> all = prefs.getAll();
        TreeMap<String, String> sorted = new TreeMap<>();
        for (Map.Entry<String, ?> entry : all.entrySet()) {
            if (entry.getKey().startsWith("cmd_")) {
                sorted.put(entry.getKey(), entry.getValue().toString());
            }
        }

        if (sorted.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("No saved commands yet. Type a command and tap 💾 Save Cmd.");
            empty.setTextColor(0xFF666666);
            empty.setTextSize(12);
            empty.setPadding(12, 8, 12, 8);
            customCommandsContainer.addView(empty);
            return;
        }

        for (Map.Entry<String, String> entry : sorted.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            String[] parts = value.split("\\|\\|", 2);
            if (parts.length < 2) continue;

            String name = parts[0];
            String cmd = parts[1];

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, 0, 0, 4);

            Button cmdBtn = new Button(this, null, 0, com.google.android.material.R.style.Widget_MaterialComponents_Button_TextButton);
            cmdBtn.setText("⚡ " + name);
            cmdBtn.setTextColor(0xFF00CCFF);
            cmdBtn.setTextSize(12);
            cmdBtn.setAllCaps(false);
            LinearLayout.LayoutParams btnParams = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
            cmdBtn.setLayoutParams(btnParams);
            cmdBtn.setGravity(android.view.Gravity.START | android.view.Gravity.CENTER_VERTICAL);
            cmdBtn.setOnClickListener(v -> {
                etCommand.setText(cmd);
                etCommand.setSelection(cmd.length());
            });

            Button delBtn = new Button(this, null, 0, com.google.android.material.R.style.Widget_MaterialComponents_Button_TextButton);
            delBtn.setText("🗑");
            delBtn.setTextSize(14);
            delBtn.setOnClickListener(v -> {
                prefs.edit().remove(key).apply();
                loadCustomCommands();
                Toast.makeText(this, "Deleted", Toast.LENGTH_SHORT).show();
            });

            row.addView(cmdBtn);
            row.addView(delBtn);
            customCommandsContainer.addView(row);
        }
    }

    private void appendOutput(String text) {
        tvOutput.append(text);
        scrollView.post(() -> scrollView.fullScroll(View.FOCUS_DOWN));
    }

    @Override
    protected void onDestroy() {
        if (resultListener != null) {
            deviceRef.child("shell_result").removeEventListener(resultListener);
        }
        super.onDestroy();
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
}
