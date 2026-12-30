package com.example.meshnetworking;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.wifi.p2p.WifiP2pDevice;
import android.net.wifi.p2p.WifiP2pDeviceList;
import android.net.wifi.p2p.WifiP2pManager;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class MainActivity extends AppCompatActivity {

    // ============================================================
    // WI-FI DIRECT
    // ============================================================

    private WifiP2pManager manager;
    private WifiP2pManager.Channel channel;

    // ============================================================
    // UI
    // ============================================================

    private TextView statusText;
    private Button discoverButton;
    private Button createGroupButton;
    private ListView deviceList;

    private Spinner destinationSpinner;

    // ============================================================
    // DISCOVERED DEVICES
    // ============================================================

    private ArrayList<String> deviceNames = new ArrayList<>();
    private List<WifiP2pDevice> currentPeers = new ArrayList<>();

    private ArrayAdapter<String> adapter;

    // ============================================================
    // TCP CONNECTIONS
    // ============================================================

    private Socket socket;
    private ServerSocket serverSocket;

    private PrintWriter output;
    private BufferedReader input;

    private ArrayList<Socket> peerSockets = new ArrayList<>();
    private ArrayList<PrintWriter> peerOutputs = new ArrayList<>();

    // ============================================================
    // MESH IDENTITY
    // ============================================================

    private String myDeviceId;
    private String myDeviceName;

    private static final String PREFS_NAME =
            "MeshNetworkingPrefs";

    private static final String KEY_DEVICE_ID =
            "device_id";

    private static final String KEY_DEVICE_NAME =
            "device_name";

    // ============================================================
    // KNOWN DEVICES
    // deviceId -> deviceName
    // ============================================================

    private HashMap<String, String> knownDevices =
            new HashMap<>();

    // ============================================================
    // PEER INFORMATION
    // PrintWriter -> device ID
    // ============================================================

    private HashMap<PrintWriter, String> peerIds =
            new HashMap<>();

    // ============================================================
    // DUPLICATE MESSAGE PROTECTION
    // ============================================================

    private HashSet<String> receivedMessageIds =
            new HashSet<>();

    // ============================================================
    // CONSTANTS
    // ============================================================

    private static final int SOCKET_PORT = 8888;

    private static final int PERMISSION_REQUEST_CODE = 100;


    // ============================================================
    // CONNECTION INFO LISTENER
    // ============================================================

    private final WifiP2pManager.ConnectionInfoListener
            connectionInfoListener =
            info -> {

                if (info.groupFormed) {

                    if (info.isGroupOwner) {

                        statusText.setText(
                                "Status: Connected - Group Owner"
                        );

                        startServer();

                    } else {

                        statusText.setText(
                                "Status: Connected"
                        );

                        String groupOwnerAddress =
                                info.groupOwnerAddress
                                        .getHostAddress();

                        connectToServer(
                                groupOwnerAddress
                        );
                    }
                }
            };


    // ============================================================
    // CONNECT TO WI-FI DIRECT DEVICE
    // ============================================================

    private void connectToDevice(WifiP2pDevice device) {

        WifiP2pManager manager =
                this.manager;

        WifiP2pConfigHelper.connect(
                this,
                manager,
                channel,
                device,
                statusText
        );
    }


    // ============================================================
    // START TCP SERVER
    // ============================================================

    private void startServer() {

        if (serverSocket != null &&
                !serverSocket.isClosed()) {

            return;
        }

        new Thread(() -> {

            try {

                serverSocket =
                        new ServerSocket(SOCKET_PORT);

                runOnUiThread(() ->
                        statusText.setText(
                                "Status: Server Ready"
                        )
                );

                while (true) {

                    Socket newSocket =
                            serverSocket.accept();

                    PrintWriter newOutput =
                            new PrintWriter(
                                    newSocket.getOutputStream(),
                                    true
                            );

                    BufferedReader newInput =
                            new BufferedReader(
                                    new InputStreamReader(
                                            newSocket.getInputStream()
                                    )
                            );

                    peerSockets.add(newSocket);
                    peerOutputs.add(newOutput);

                    // Send our identity immediately
                    sendHello(newOutput);

                    runOnUiThread(() ->
                            statusText.setText(
                                    "Status: " +
                                            peerSockets.size() +
                                            " peer(s) connected"
                            )
                    );

                    receiveFromPeer(
                            newInput,
                            newOutput
                    );
                }

            } catch (Exception e) {

                runOnUiThread(() ->
                        Toast.makeText(
                                MainActivity.this,
                                "Server error: " +
                                        e.getMessage(),
                                Toast.LENGTH_LONG
                        ).show()
                );
            }

        }).start();
    }


    // ============================================================
    // SEND HELLO
    // ============================================================

    private void sendHello(PrintWriter writer) {

        writer.println(
                "HELLO|" +
                        myDeviceId +
                        "|" +
                        myDeviceName
        );
    }


    // ============================================================
    // RECEIVE FROM PEER
    // ============================================================

    private void receiveFromPeer(
            BufferedReader peerInput,
            PrintWriter sourceOutput) {

        new Thread(() -> {

            try {

                String message;

                while ((message =
                        peerInput.readLine()) != null) {

                    // ====================================================
                    // HELLO MESSAGE
                    // ====================================================

                    if (message.startsWith("HELLO|")) {

                        handleHello(
                                message,
                                sourceOutput
                        );

                        continue;
                    }

                    // ====================================================
                    // DEVICE LIST MESSAGE
                    // ====================================================

                    if (message.startsWith("PEERS|")) {

                        handlePeerList(message);

                        continue;
                    }

                    // ====================================================
                    // NORMAL MESSAGE
                    // ====================================================

                    if (message.startsWith("MSG|")) {

                        handleMeshMessage(
                                message,
                                sourceOutput
                        );
                    }
                }

            } catch (Exception e) {

                runOnUiThread(() ->
                        statusText.setText(
                                "Status: Peer disconnected"
                        )
                );
            }

        }).start();
    }


    // ============================================================
    // HANDLE HELLO
    // ============================================================

    private void handleHello(
            String message,
            PrintWriter sourceOutput) {

        try {

            String[] parts =
                    message.split("\\|", 3);

            if (parts.length != 3) {
                return;
            }

            String deviceId = parts[1];
            String deviceName = parts[2];

            // Save peer identity
            peerIds.put(
                    sourceOutput,
                    deviceId
            );

            knownDevices.put(
                    deviceId,
                    deviceName
            );

            // Add ourselves to known device list
            knownDevices.put(
                    myDeviceId,
                    myDeviceName
            );

            updateDestinationSpinner();

            // Send all known devices to this peer
            sendPeerList(sourceOutput);

            // Tell all other peers about this device
            broadcastPeerList(sourceOutput);

        } catch (Exception e) {

            e.printStackTrace();
        }
    }


    // ============================================================
    // SEND PEER LIST TO ONE PEER
    // ============================================================

    private void sendPeerList(
            PrintWriter target) {

        StringBuilder builder =
                new StringBuilder();

        builder.append("PEERS|");

        boolean first = true;

        for (Map.Entry<String, String> entry :
                knownDevices.entrySet()) {

            if (!first) {
                builder.append(",");
            }

            builder.append(
                    entry.getKey()
            );

            builder.append("=");

            builder.append(
                    entry.getValue()
            );

            first = false;
        }

        target.println(
                builder.toString()
        );
    }


    // ============================================================
    // BROADCAST PEER LIST
    // ============================================================

    private void broadcastPeerList(
            PrintWriter excludeWriter) {

        for (PrintWriter writer :
                new ArrayList<>(peerOutputs)) {

            if (writer != excludeWriter) {

                sendPeerList(writer);
            }
        }
    }


    // ============================================================
    // HANDLE PEER LIST
    // ============================================================

    private void handlePeerList(
            String message) {

        try {

            String data =
                    message.substring(
                            "PEERS|".length()
                    );

            if (data.trim().isEmpty()) {
                return;
            }

            String[] devices =
                    data.split(",");

            for (String device :
                    devices) {

                String[] pair =
                        device.split("=", 2);

                if (pair.length == 2) {

                    knownDevices.put(
                            pair[0],
                            pair[1]
                    );
                }
            }

            runOnUiThread(() ->
                    updateDestinationSpinner()
            );

        } catch (Exception e) {

            e.printStackTrace();
        }
    }


    // ============================================================
    // HANDLE NORMAL MESH MESSAGE
    // ============================================================

    private void handleMeshMessage(
            String message,
            PrintWriter sourceOutput) {

        try {

            String[] parts =
                    message.split("\\|", 5);

            if (parts.length != 5) {
                return;
            }

            String messageId = parts[1];

            String destinationId =
                    parts[2];

            int hopCount =
                    Integer.parseInt(parts[3]);

            String actualMessage =
                    parts[4];


            // ========================================================
            // DUPLICATE CHECK
            // ========================================================

            if (receivedMessageIds.contains(
                    messageId)) {

                return;
            }

            receivedMessageIds.add(
                    messageId
            );


            // ========================================================
            // IS THIS DEVICE THE DESTINATION?
            // ========================================================

            if (destinationId.equals(
                    myDeviceId)) {

                final int receivedHops =
                        hopCount;

                runOnUiThread(() -> {

                    TextView receivedMessages =
                            findViewById(
                                    R.id.receivedMessages
                            );

                    receivedMessages.append(
                            "\n" +
                                    actualMessage +
                                    " [Hops: " +
                                    receivedHops +
                                    "]"
                    );
                });

                return;
            }


            // ========================================================
            // FORWARD MESSAGE
            // ========================================================

            hopCount++;

            String forwardedPacket =
                    "MSG|" +
                            messageId +
                            "|" +
                            destinationId +
                            "|" +
                            hopCount +
                            "|" +
                            actualMessage;


            // ========================================================
            // TRY DIRECT DESTINATION FIRST
            // ========================================================

            boolean sentDirectly = false;

            for (PrintWriter writer :
                    new ArrayList<>(peerOutputs)) {

                String peerId =
                        peerIds.get(writer);

                if (peerId != null &&
                        peerId.equals(
                                destinationId
                        )) {

                    writer.println(
                            forwardedPacket
                    );

                    sentDirectly = true;

                    break;
                }
            }


            // ========================================================
            // IF DESTINATION IS NOT DIRECTLY CONNECTED,
            // FORWARD TO OTHER PEERS
            // ========================================================

            if (!sentDirectly) {

                for (PrintWriter writer :
                        new ArrayList<>(peerOutputs)) {

                    if (writer != sourceOutput) {

                        writer.println(
                                forwardedPacket
                        );
                    }
                }
            }

        } catch (Exception e) {

            e.printStackTrace();
        }
    }


    // ============================================================
    // CONNECT TCP TO GROUP OWNER
    // ============================================================

    private void connectToServer(
            String hostAddress) {

        new Thread(() -> {

            try {

                Thread.sleep(1500);

                Socket newSocket =
                        new Socket(
                                InetAddress.getByName(
                                        hostAddress
                                ),
                                SOCKET_PORT
                        );

                PrintWriter newOutput =
                        new PrintWriter(
                                newSocket.getOutputStream(),
                                true
                        );

                BufferedReader newInput =
                        new BufferedReader(
                                new InputStreamReader(
                                        newSocket.getInputStream()
                                )
                        );

                socket = newSocket;

                output = newOutput;

                input = newInput;

                peerSockets.add(
                        newSocket
                );

                peerOutputs.add(
                        newOutput
                );

                // Send our identity
                sendHello(
                        newOutput
                );

                runOnUiThread(() ->
                        statusText.setText(
                                "Status: Communication Ready"
                        )
                );

                receiveFromPeer(
                        newInput,
                        newOutput
                );

            } catch (Exception e) {

                runOnUiThread(() ->
                        Toast.makeText(
                                MainActivity.this,
                                "Connection error: " +
                                        e.getMessage(),
                                Toast.LENGTH_LONG
                        ).show()
                );
            }

        }).start();
    }


    // ============================================================
    // UPDATE DESTINATION SPINNER
    // ============================================================

    private void updateDestinationSpinner() {

        if (destinationSpinner == null) {
            return;
        }

        ArrayList<String> names =
                new ArrayList<>();

        final ArrayList<String> ids =
                new ArrayList<>();

        for (Map.Entry<String, String> entry :
                knownDevices.entrySet()) {

            // Don't show ourselves as destination
            if (!entry.getKey().equals(
                    myDeviceId
            )) {

                ids.add(
                        entry.getKey()
                );

                names.add(
                        entry.getValue()
                );
            }
        }

        ArrayAdapter<String> destinationAdapter =
                new ArrayAdapter<>(
                        this,
                        android.R.layout.simple_spinner_item,
                        names
                );

        destinationAdapter.setDropDownViewResource(
                android.R.layout.simple_spinner_dropdown_item
        );

        destinationSpinner.setAdapter(
                destinationAdapter
        );

        // Store IDs in tag
        destinationSpinner.setTag(
                ids
        );
    }


    // ============================================================
    // CREATE MESH GROUP
    // ============================================================

    private void createMeshGroup() {

        if (!checkWifiPermission()) {

            requestWifiPermission();

            return;
        }

        statusText.setText(
                "Status: Creating Mesh Group..."
        );

        manager.createGroup(
                channel,
                new WifiP2pManager.ActionListener() {

                    @Override
                    public void onSuccess() {

                        statusText.setText(
                                "Status: Mesh Group Created - Group Owner"
                        );

                        Toast.makeText(
                                MainActivity.this,
                                "This phone is now Group Owner",
                                Toast.LENGTH_SHORT
                        ).show();

                        startServer();
                    }

                    @Override
                    public void onFailure(
                            int reason) {

                        statusText.setText(
                                "Status: Group Creation Failed"
                        );

                        Toast.makeText(
                                MainActivity.this,
                                "Group creation failed: " +
                                        reason,
                                Toast.LENGTH_LONG
                        ).show();
                    }
                }
        );
    }


    // ============================================================
    // ON CREATE
    // ============================================================

    @Override
    protected void onCreate(
            Bundle savedInstanceState) {

        super.onCreate(
                savedInstanceState
        );

        setContentView(
                R.layout.activity_main
        );


        // ========================================================
        // GET DEVICE IDENTITY
        // ========================================================

        loadDeviceIdentity();


        // ========================================================
        // CONNECT UI
        // ========================================================

        statusText =
                findViewById(
                        R.id.statusText
                );

        discoverButton =
                findViewById(
                        R.id.discoverButton
                );

        createGroupButton =
                findViewById(
                        R.id.createGroupButton
                );

        deviceList =
                findViewById(
                        R.id.deviceList
                );

        destinationSpinner =
                findViewById(
                        R.id.destinationSpinner
                );


        // ========================================================
        // SHOW DEVICE NAME
        // ========================================================

        statusText.setText(
                "My Device: " +
                        myDeviceName
        );


        // ========================================================
        // CREATE GROUP BUTTON
        // ========================================================

        createGroupButton.setOnClickListener(
                v -> createMeshGroup()
        );


        // ========================================================
        // MESSAGE UI
        // ========================================================

        Button sendButton =
                findViewById(
                        R.id.sendButton
                );

        EditText messageInput =
                findViewById(
                        R.id.messageInput
                );


        // ========================================================
        // SEND BUTTON
        // ========================================================

        sendButton.setOnClickListener(
                v -> {

                    String message =
                            messageInput
                                    .getText()
                                    .toString()
                                    .trim();

                    if (message.isEmpty()) {

                        Toast.makeText(
                                MainActivity.this,
                                "Enter message",
                                Toast.LENGTH_SHORT
                        ).show();

                        return;
                    }


                    if (peerOutputs.isEmpty()) {

                        Toast.makeText(
                                MainActivity.this,
                                "No connected peers",
                                Toast.LENGTH_SHORT
                        ).show();

                        return;
                    }


                    // Get selected destination position
                    int position =
                            destinationSpinner
                                    .getSelectedItemPosition();


                    Object tag =
                            destinationSpinner.getTag();


                    if (!(tag instanceof ArrayList)) {

                        Toast.makeText(
                                MainActivity.this,
                                "No destination available",
                                Toast.LENGTH_SHORT
                        ).show();

                        return;
                    }


                    ArrayList<String> ids =
                            (ArrayList<String>) tag;


                    if (position < 0 ||
                            position >= ids.size()) {

                        Toast.makeText(
                                MainActivity.this,
                                "Select a destination",
                                Toast.LENGTH_SHORT
                        ).show();

                        return;
                    }


                    String destinationId =
                            ids.get(position);


                    new Thread(() -> {

                        String messageId =
                                UUID.randomUUID()
                                        .toString();


                        String packet =
                                "MSG|" +
                                        messageId +
                                        "|" +
                                        destinationId +
                                        "|0|" +
                                        message;


                        // =================================================
                        // Try to send directly to destination
                        // =================================================

                        boolean sentDirectly =
                                false;


                        for (PrintWriter writer :
                                new ArrayList<>(
                                        peerOutputs
                                )) {

                            String peerId =
                                    peerIds.get(
                                            writer
                                    );


                            if (peerId != null &&
                                    peerId.equals(
                                            destinationId
                                    )) {

                                writer.println(
                                        packet
                                );

                                sentDirectly =
                                        true;

                                break;
                            }
                        }


                        // =================================================
                        // Otherwise send to peers.
                        // The relay will forward it.
                        // =================================================

                        if (!sentDirectly) {

                            for (PrintWriter writer :
                                    new ArrayList<>(
                                            peerOutputs
                                    )) {

                                writer.println(
                                        packet
                                );
                            }
                        }


                        runOnUiThread(() ->
                                messageInput.setText("")
                        );

                    }).start();
                }
        );


        // ========================================================
        // DISCOVERED DEVICE LIST
        // ========================================================

        adapter =
                new ArrayAdapter<>(
                        this,
                        android.R.layout.simple_list_item_1,
                        deviceNames
                );

        deviceList.setAdapter(
                adapter
        );


        // ========================================================
        // DEVICE CLICK
        // ========================================================

        deviceList.setOnItemClickListener(
                (parent, view, position, id) -> {

                    WifiP2pDevice selectedDevice =
                            new ArrayList<>(
                                    currentPeers
                            ).get(position);

                    connectToDevice(
                            selectedDevice
                    );
                }
        );


        // ========================================================
        // WI-FI DIRECT MANAGER
        // ========================================================

        manager =
                (WifiP2pManager)
                        getSystemService(
                                Context.WIFI_P2P_SERVICE
                        );

        channel =
                manager.initialize(
                        this,
                        getMainLooper(),
                        null
                );


        // ========================================================
        // DISCOVER BUTTON
        // ========================================================

        discoverButton.setOnClickListener(
                v -> {

                    if (checkWifiPermission()) {

                        discoverDevices();

                    } else {

                        requestWifiPermission();
                    }
                }
        );
    }


    // ============================================================
    // LOAD DEVICE IDENTITY
    // ============================================================

    private void loadDeviceIdentity() {

        SharedPreferences preferences =
                getSharedPreferences(
                        PREFS_NAME,
                        MODE_PRIVATE
                );


        myDeviceId =
                preferences.getString(
                        KEY_DEVICE_ID,
                        null
                );


        myDeviceName =
                preferences.getString(
                        KEY_DEVICE_NAME,
                        null
                );


        // Generate permanent ID
        if (myDeviceId == null) {

            myDeviceId =
                    UUID.randomUUID()
                            .toString();

            preferences.edit()
                    .putString(
                            KEY_DEVICE_ID,
                            myDeviceId
                    )
                    .apply();
        }


        // Ask for name if not set
        if (myDeviceName == null ||
                myDeviceName.trim().isEmpty()) {

            showDeviceNameDialog();

        } else {

            knownDevices.put(
                    myDeviceId,
                    myDeviceName
            );
        }
    }


    // ============================================================
    // DEVICE NAME DIALOG
    // ============================================================

    private void showDeviceNameDialog() {

        EditText input =
                new EditText(this);

        input.setHint(
                "Enter your device name"
        );

        input.setInputType(
                InputType.TYPE_CLASS_TEXT
        );


        AlertDialog dialog =
                new AlertDialog.Builder(this)
                        .setTitle(
                                "Set Device Name"
                        )
                        .setMessage(
                                "Choose a name that other mesh users can see."
                        )
                        .setView(input)
                        .setCancelable(false)
                        .setPositiveButton(
                                "SAVE",
                                null
                        )
                        .create();


        dialog.setOnShowListener(
                d -> {

                    dialog.getButton(
                            AlertDialog.BUTTON_POSITIVE
                    ).setOnClickListener(
                            v -> {

                                String name =
                                        input.getText()
                                                .toString()
                                                .trim();

                                if (name.isEmpty()) {

                                    input.setError(
                                            "Enter a device name"
                                    );

                                    return;
                                }


                                myDeviceName =
                                        name;


                                getSharedPreferences(
                                        PREFS_NAME,
                                        MODE_PRIVATE
                                ).edit()
                                        .putString(
                                                KEY_DEVICE_NAME,
                                                myDeviceName
                                        )
                                        .apply();


                                knownDevices.put(
                                        myDeviceId,
                                        myDeviceName
                                );


                                statusText =
                                        findViewById(
                                                R.id.statusText
                                        );


                                statusText.setText(
                                        "My Device: " +
                                                myDeviceName
                                );


                                dialog.dismiss();
                            }
                    );
                }
        );


        dialog.show();
    }


    // ============================================================
    // CHECK PERMISSION
    // ============================================================

    private boolean checkWifiPermission() {

        if (Build.VERSION.SDK_INT >=
                Build.VERSION_CODES.TIRAMISU) {

            return ActivityCompat.checkSelfPermission(
                    this,
                    Manifest.permission.NEARBY_WIFI_DEVICES
            ) == PackageManager.PERMISSION_GRANTED;

        } else {

            return ActivityCompat.checkSelfPermission(
                    this,
                    Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED;
        }
    }


    // ============================================================
    // REQUEST PERMISSION
    // ============================================================

    private void requestWifiPermission() {

        if (Build.VERSION.SDK_INT >=
                Build.VERSION_CODES.TIRAMISU) {

            ActivityCompat.requestPermissions(
                    this,
                    new String[]{
                            Manifest.permission
                                    .NEARBY_WIFI_DEVICES
                    },
                    PERMISSION_REQUEST_CODE
            );

        } else {

            ActivityCompat.requestPermissions(
                    this,
                    new String[]{
                            Manifest.permission
                                    .ACCESS_FINE_LOCATION
                    },
                    PERMISSION_REQUEST_CODE
            );
        }
    }


    // ============================================================
    // DISCOVER DEVICES
    // ============================================================

    private void discoverDevices() {

        statusText.setText(
                "Status: Discovering devices..."
        );


        if (Build.VERSION.SDK_INT >=
                Build.VERSION_CODES.TIRAMISU) {

            if (ActivityCompat.checkSelfPermission(
                    this,
                    Manifest.permission
                            .NEARBY_WIFI_DEVICES
            ) != PackageManager.PERMISSION_GRANTED) {

                return;
            }

        } else {

            if (ActivityCompat.checkSelfPermission(
                    this,
                    Manifest.permission
                            .ACCESS_FINE_LOCATION
            ) != PackageManager.PERMISSION_GRANTED) {

                return;
            }
        }


        manager.discoverPeers(
                channel,
                new WifiP2pManager.ActionListener() {

                    @Override
                    public void onSuccess() {

                        Toast.makeText(
                                MainActivity.this,
                                "Discovery started",
                                Toast.LENGTH_SHORT
                        ).show();

                        statusText.setText(
                                "Status: Searching..."
                        );
                    }


                    @Override
                    public void onFailure(
                            int reason) {

                        Toast.makeText(
                                MainActivity.this,
                                "Discovery failed: " +
                                        reason,
                                Toast.LENGTH_SHORT
                        ).show();

                        statusText.setText(
                                "Status: Discovery failed"
                        );
                    }
                }
        );
    }


    // ============================================================
    // REQUEST CONNECTION INFO
    // ============================================================

    private void requestConnectionInfo() {

        if (!checkWifiPermission()) {
            return;
        }

        manager.requestConnectionInfo(
                channel,
                connectionInfoListener
        );
    }


    // ============================================================
    // BROADCAST RECEIVER
    // ============================================================

    private final BroadcastReceiver receiver =
            new BroadcastReceiver() {

                @Override
                public void onReceive(
                        Context context,
                        Intent intent) {

                    String action =
                            intent.getAction();


                    if (WifiP2pManager
                            .WIFI_P2P_PEERS_CHANGED_ACTION
                            .equals(action)) {

                        requestPeerList();
                    }


                    if (WifiP2pManager
                            .WIFI_P2P_CONNECTION_CHANGED_ACTION
                            .equals(action)) {

                        requestConnectionInfo();
                    }
                }
            };


    // ============================================================
    // REQUEST PEER LIST
    // ============================================================

    private void requestPeerList() {

        if (!checkWifiPermission()) {
            return;
        }

        manager.requestPeers(
                channel,
                peerListListener
        );
    }


    // ============================================================
    // PEER LISTENER
    // ============================================================

    private final WifiP2pManager.PeerListListener
            peerListListener =
            new WifiP2pManager.PeerListListener() {

                @Override
                public void onPeersAvailable(
                        WifiP2pDeviceList peerList) {

                    currentPeers.clear();

                    currentPeers.addAll(
                            peerList.getDeviceList()
                    );


                    deviceNames.clear();


                    for (WifiP2pDevice device :
                            peerList.getDeviceList()) {

                        deviceNames.add(
                                device.deviceName
                        );
                    }


                    adapter.notifyDataSetChanged();


                    statusText.setText(
                            "Status: " +
                                    deviceNames.size() +
                                    " device(s) found"
                    );
                }
            };


    // ============================================================
    // RESUME
    // ============================================================

    @Override
    protected void onResume() {

        super.onResume();


        IntentFilter filter =
                new IntentFilter();


        filter.addAction(
                WifiP2pManager
                        .WIFI_P2P_PEERS_CHANGED_ACTION
        );

        filter.addAction(
                WifiP2pManager
                        .WIFI_P2P_CONNECTION_CHANGED_ACTION
        );


        if (Build.VERSION.SDK_INT >=
                Build.VERSION_CODES.TIRAMISU) {

            registerReceiver(
                    receiver,
                    filter,
                    Context.RECEIVER_NOT_EXPORTED
            );

        } else {

            registerReceiver(
                    receiver,
                    filter
            );
        }
    }


    // ============================================================
    // PAUSE
    // ============================================================

    @Override
    protected void onPause() {

        super.onPause();

        try {

            unregisterReceiver(
                    receiver
            );

        } catch (Exception ignored) {
        }
    }


    // ============================================================
    // HELPER CLASS FOR WI-FI DIRECT CONNECTION
    // ============================================================

    private static class WifiP2pConfigHelper {

        static void connect(
                MainActivity activity,
                WifiP2pManager manager,
                WifiP2pManager.Channel channel,
                WifiP2pDevice device,
                TextView statusText) {

            android.net.wifi.p2p.WifiP2pConfig config =
                    new android.net.wifi.p2p.WifiP2pConfig();

            config.deviceAddress =
                    device.deviceAddress;


            statusText.setText(
                    "Status: Connecting to " +
                            device.deviceName
            );


            if (Build.VERSION.SDK_INT >=
                    Build.VERSION_CODES.TIRAMISU) {

                if (ActivityCompat.checkSelfPermission(
                        activity,
                        Manifest.permission
                                .NEARBY_WIFI_DEVICES
                ) != PackageManager.PERMISSION_GRANTED) {

                    return;
                }

            } else {

                if (ActivityCompat.checkSelfPermission(
                        activity,
                        Manifest.permission
                                .ACCESS_FINE_LOCATION
                ) != PackageManager.PERMISSION_GRANTED) {

                    return;
                }
            }


            manager.connect(
                    channel,
                    config,
                    new WifiP2pManager.ActionListener() {

                        @Override
                        public void onSuccess() {

                            Toast.makeText(
                                    activity,
                                    "Connection started",
                                    Toast.LENGTH_SHORT
                            ).show();
                        }


                        @Override
                        public void onFailure(
                                int reason) {

                            statusText.setText(
                                    "Status: Connection failed"
                            );

                            Toast.makeText(
                                    activity,
                                    "Connection failed: " +
                                            reason,
                                    Toast.LENGTH_SHORT
                            ).show();
                        }
                    }
            );
        }
    }
}