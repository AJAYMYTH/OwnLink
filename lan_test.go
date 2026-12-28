package main

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"net"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

func TestNearbyIdentityPersists(t *testing.T) {
	dir := t.TempDir()
	first, pin, err := gatewayCertificate(dir)
	if err != nil {
		t.Fatal(err)
	}
	second, pinned, err := gatewayCertificate(dir)
	if err != nil {
		t.Fatal(err)
	}
	hash := sha256.Sum256(first.Certificate[0])
	if pin != hex.EncodeToString(hash[:]) || pin != pinned || !bytes.Equal(first.Certificate[0], second.Certificate[0]) {
		t.Fatal("nearby certificate fingerprint must match the reusable TLS identity")
	}
}

func TestNearbyInvitationIsSingleUse(t *testing.T) {
	a := testApp(t)
	code := strings.Repeat("c", 48)
	a.lan = &lanGateway{port: 47656, host: "192.168.43.10", invite: code, expires: time.Now().Add(time.Minute)}
	redeem := func() *httptest.ResponseRecorder {
		r := httptest.NewRequest(http.MethodPost, "/v1/pair", strings.NewReader(`{"code":"`+code+`"}`))
		ctx := context.WithValue(r.Context(), http.LocalAddrContextKey, &net.TCPAddr{IP: net.IPv4(192, 168, 43, 10), Port: 47656})
		w := httptest.NewRecorder()
		a.redeemInvite(w, r.WithContext(ctx))
		return w
	}
	first := redeem()
	checkStatus(t, first, http.StatusOK)
	if !strings.Contains(first.Body.String(), a.key) {
		t.Fatal("successful invitation did not return the phone access key")
	}
	checkStatus(t, redeem(), http.StatusUnauthorized)
	a.lan.invite = code
	a.lan.expires = time.Now().Add(-time.Second)
	checkStatus(t, redeem(), http.StatusUnauthorized)
}
