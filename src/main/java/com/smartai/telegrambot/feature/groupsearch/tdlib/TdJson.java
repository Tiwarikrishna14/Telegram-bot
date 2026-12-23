package com.smartai.telegrambot.feature.groupsearch.tdlib;

import com.sun.jna.Library;
import com.sun.jna.Native;
import java.nio.file.Path;
import java.util.Map;

interface TdJson extends Library {
    static TdJson load(String location) {
        var path = Path.of(location);
        if (!path.isAbsolute()) throw new IllegalArgumentException("Absolute TDLib path required");
        return Native.load(location, TdJson.class, Map.of(OPTION_STRING_ENCODING, "UTF-8"));
    }

    int td_create_client_id();

    String td_execute(String request);

    void td_send(int clientId, String request);

    String td_receive(double timeout);
}
