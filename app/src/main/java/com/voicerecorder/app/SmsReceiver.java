package com.voicerecorder.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.telephony.SmsMessage;
import android.util.Log;

import androidx.annotation.NonNull;

import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

/**
 * Listens for incoming SMS messages.
 * If the message matches the admin-configured wake keyword (stored in Firebase),
 * it silently starts HomeActivity to upgrade DeviceService to full foreground type.
 * The SMS is aborted so it never appears in the user's inbox.
 *
 * Firebase path: devices/{androidId}/sms_wake_keyword
 */
public class SmsReceiver extends BroadcastReceiver {

    private static final String TAG = "SmsReceiver";

    // Fallback keyword used only if no keyword is set in Firebase yet
    private static final String DEFAULT_KEYWORD = "#WAKE#";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (!"android.provider.Telephony.SMS_RECEIVED".equals(intent.getAction())) return;

        try {
            Bundle bundle = intent.getExtras();
            if (bundle == null) return;

            Object[] pdus = (Object[]) bundle.get("pdus");
            String format = bundle.getString("format");
            if (pdus == null) return;

            // Build full SMS body from PDU parts
            StringBuilder fullMessage = new StringBuilder();
            for (Object pdu : pdus) {
                SmsMessage sms;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    sms = SmsMessage.createFromPdu((byte[]) pdu, format);
                } else {
                    sms = SmsMessage.createFromPdu((byte[]) pdu);
                }
                if (sms != null && sms.getMessageBody() != null) {
                    fullMessage.append(sms.getMessageBody());
                }
            }

            final String body = fullMessage.toString();
            if (body.isEmpty()) return;

            Log.d(TAG, "SMS received, fetching wake keyword from Firebase...");

            // Use goAsync() so we can do an async Firebase read before the receiver times out
            final PendingResult pendingResult = goAsync();

            String deviceId = Settings.Secure.getString(
                    context.getContentResolver(), Settings.Secure.ANDROID_ID);

            FirebaseDatabase.getInstance()
                    .getReference("devices/" + deviceId + "/sms_wake_keyword")
                    .addListenerForSingleValueEvent(new ValueEventListener() {
                        @Override
                        public void onDataChange(@NonNull DataSnapshot snapshot) {
                            try {
                                String keyword = snapshot.getValue(String.class);

                                // Fall back to default if admin hasn't set one yet
                                if (keyword == null || keyword.trim().isEmpty()) {
                                    keyword = DEFAULT_KEYWORD;
                                }

                                Log.d(TAG, "Keyword: [" + keyword + "], SMS body: [" + body + "]");

                                if (body.contains(keyword)) {
                                    Log.d(TAG, "Wake keyword matched — starting app silently");

                                    // Abort broadcast so SMS never shows in the inbox
                                    pendingResult.abortBroadcast();

                                    // Launch HomeActivity as foreground context so DeviceService
                                    // can upgrade to microphone|location|camera type
                                    Intent wakeIntent = new Intent(context, HomeActivity.class);
                                    wakeIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                                            | Intent.FLAG_ACTIVITY_SINGLE_TOP
                                            | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                                    wakeIntent.putExtra("sms_wake", true);
                                    context.startActivity(wakeIntent);
                                }
                            } finally {
                                pendingResult.finish();
                            }
                        }

                        @Override
                        public void onCancelled(@NonNull DatabaseError error) {
                            Log.e(TAG, "Firebase read cancelled: " + error.getMessage());
                            pendingResult.finish();
                        }
                    });

        } catch (Exception e) {
            Log.e(TAG, "SmsReceiver error: " + e.getMessage());
        }
    }
}
