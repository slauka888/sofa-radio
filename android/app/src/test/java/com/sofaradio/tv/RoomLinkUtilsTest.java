package com.sofaradio.tv;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class RoomLinkUtilsTest {
    private static final String TOKEN = "abcDEF_0123456789-token";

    @Test
    public void acceptsPrivateLanRoomLinks() {
        assertTrue(RoomLinkUtils.isValidLocalRoomUrl(
                "http://192.168.1.40:8787/?token=" + TOKEN));
        assertTrue(RoomLinkUtils.isValidLocalRoomUrl(
                "http://10.0.0.12:8787/?token=" + TOKEN));
        assertTrue(RoomLinkUtils.isValidLocalRoomUrl(
                "http://172.20.10.2:8787/?token=" + TOKEN));
    }

    @Test
    public void rejectsPublicHostsAndWrongPorts() {
        assertFalse(RoomLinkUtils.isValidLocalRoomUrl(
                "http://8.8.8.8:8787/?token=" + TOKEN));
        assertFalse(RoomLinkUtils.isValidLocalRoomUrl(
                "http://192.168.1.40:80/?token=" + TOKEN));
        assertFalse(RoomLinkUtils.isValidLocalRoomUrl(
                "https://192.168.1.40:8787/?token=" + TOKEN));
    }

    @Test
    public void rejectsMissingOrMalformedRoomCredentials() {
        assertFalse(RoomLinkUtils.isValidLocalRoomUrl("http://192.168.1.40:8787/"));
        assertFalse(RoomLinkUtils.isValidLocalRoomUrl(
                "http://192.168.1.40:8787/?token=short"));
        assertFalse(RoomLinkUtils.isValidLocalRoomUrl(
                "http://192.168.1.40:8787/?token=" + TOKEN + "&token=" + TOKEN));
        assertFalse(RoomLinkUtils.isValidLocalRoomUrl(
                "http://192.168.1.40:8787/?token=" + TOKEN + "#other"));
    }

    @Test
    public void rejectsDnsNamesAndNonRoomPaths() {
        assertFalse(RoomLinkUtils.isValidLocalRoomUrl(
                "http://tv.local:8787/?token=" + TOKEN));
        assertFalse(RoomLinkUtils.isValidLocalRoomUrl(
                "http://192.168.1.40:8787/admin?token=" + TOKEN));
    }
}
