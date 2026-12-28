package main

import (
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/hex"
	"encoding/json"
	"encoding/pem"
	"errors"
	"fmt"
	"math/big"
	"net"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"

	qrcode "github.com/skip2/go-qrcode"
)

const discoveryPort = 47657

type lanGateway struct {
	port int
	pin  string
	name string

	mu      sync.Mutex
	invite  string
	host    string
	expires time.Time
}

type lanAddress struct {
	IP        string `json:"ip"`
	Interface string `json:"interface"`
	network   *net.IPNet
}

func lanAddresses() []lanAddress {
	results := []lanAddress{}
	interfaces, _ := net.Interfaces()
	for _, iface := range interfaces {
		if iface.Flags&net.FlagUp == 0 || iface.Flags&net.FlagBroadcast == 0 || iface.Flags&net.FlagLoopback != 0 {
			continue
		}
		if strings.HasPrefix(iface.Name, "virbr") || strings.HasPrefix(iface.Name, "veth") ||
			strings.HasPrefix(iface.Name, "docker") {
			continue
		}
		addrs, _ := iface.Addrs()
		for _, addr := range addrs {
			ip, network, err := net.ParseCIDR(addr.String())
			if err == nil && ip.To4() != nil && ip.IsPrivate() {
				results = append(results, lanAddress{ip.String(), iface.Name, network})
			}
		}
	}
	sort.SliceStable(results, func(i, j int) bool {
		return strings.HasPrefix(results[i].Interface, "wl") && !strings.HasPrefix(results[j].Interface, "wl")
	})
	return results
}

func (a *app) pairingHTTP(w http.ResponseWriter, r *http.Request) {
	a.lan.pairingHTTP(w, r)
}

func (g *lanGateway) pairingHTTP(w http.ResponseWriter, r *http.Request) {
	if g == nil {
		http.Error(w, "The nearby gateway is unavailable.", http.StatusServiceUnavailable)
		return
	}
	if r.Method == http.MethodDelete {
		g.mu.Lock()
		g.invite = ""
		g.mu.Unlock()
		w.WriteHeader(http.StatusNoContent)
		return
	}
	if r.Method == http.MethodGet {
		g.mu.Lock()
		active := g.invite != "" && time.Now().Before(g.expires)
		g.mu.Unlock()
		writeJSON(w, http.StatusOK, map[string]any{"active": active, "addresses": lanAddresses()})
		return
	}
	var input struct{ Host string }
	if err := readJSON(w, r, 512, &input); err != nil {
		http.Error(w, "Select a local network address.", http.StatusBadRequest)
		return
	}
	addresses := lanAddresses()
	if input.Host == "" && len(addresses) > 0 {
		input.Host = addresses[0].IP
	}
	ok := false
	for _, addr := range addresses {
		if addr.IP == input.Host {
			ok = true
			break
		}
	}
	if !ok {
		http.Error(w, "Connect Fedora to a Wi-Fi network or your Redmi hotspot first.", http.StatusConflict)
		return
	}
	code, err := randomID(24)
	if err != nil {
		http.Error(w, "Could not create a pairing code.", http.StatusInternalServerError)
		return
	}
	target := url.URL{Scheme: "ownlink", Host: "pair"}
	target.RawQuery = url.Values{
		"host": {input.Host}, "port": {strconv.Itoa(g.port)}, "pin": {g.pin}, "code": {code},
	}.Encode()
	png, err := qrcode.Encode(target.String(), qrcode.Medium, 480)
	if err != nil {
		http.Error(w, "Could not draw the QR code.", http.StatusInternalServerError)
		return
	}
	g.mu.Lock()
	g.invite, g.host, g.expires = code, input.Host, time.Now().Add(5*time.Minute)
	expiration := g.expires
	g.mu.Unlock()
	writeJSON(w, http.StatusOK, map[string]any{"qr": png, "expires": expiration, "host": input.Host})
}

func (a *app) lanHandler() http.Handler {
	phone := a.phoneHandler()
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		secureHeaders(w)
		peer, _, peerErr := net.SplitHostPort(r.RemoteAddr)
		local, _ := r.Context().Value(http.LocalAddrContextKey).(net.Addr)
		if peerErr != nil || local == nil || !samePrivateNetwork(peer, local.String()) {
			http.Error(w, "Connect to the same local network.", http.StatusForbidden)
			return
		}
		if r.Method == http.MethodPost && r.URL.Path == "/v1/pair" {
			a.redeemInvite(w, r)
			return
		}
		phone.ServeHTTP(w, r)
	})
}

func samePrivateNetwork(peer, local string) bool {
	host, _, err := net.SplitHostPort(local)
	remoteIP := net.ParseIP(peer)
	if err != nil || remoteIP == nil || !remoteIP.IsPrivate() {
		return false
	}
	for _, addr := range lanAddresses() {
		if addr.IP == host && addr.network.Contains(remoteIP) {
			return true
		}
	}
	return false
}

func (a *app) redeemInvite(w http.ResponseWriter, r *http.Request) {
	var input struct{ Code string }
	if err := readJSON(w, r, 512, &input); err != nil || len(input.Code) != 48 {
		http.Error(w, "Open a new QR code on Fedora.", http.StatusBadRequest)
		return
	}
	g := a.lan
	g.mu.Lock()
	defer g.mu.Unlock()
	local, _ := r.Context().Value(http.LocalAddrContextKey).(net.Addr)
	if local == nil || local.String() != net.JoinHostPort(g.host, strconv.Itoa(g.port)) ||
		time.Now().After(g.expires) || subtle.ConstantTimeCompare([]byte(g.invite), []byte(input.Code)) != 1 {
		http.Error(w, "This QR code has expired or was used. Open a new code on Fedora.", http.StatusUnauthorized)
		return
	}
	g.invite = ""
	a.phoneMu.Lock()
	a.lastSeen = time.Now()
	a.lastRoute = "nearby"
	if model := strings.TrimSpace(r.Header.Get("X-OwnLink-Device")); model != "" && len(model) <= 128 {
		a.phoneName = model
	}
	a.phoneMu.Unlock()
	writeJSON(w, http.StatusOK, map[string]string{"key": a.key})
}

func gatewayTargets(address lanAddress) []net.IP {
	ip := address.IP
	broadcast := net.ParseIP(ip).To4()
	for i := range broadcast {
		broadcast[i] |= ^address.network.Mask[i]
	}
	targets := []net.IP{broadcast}
	// A phone hosting the hotspot can receive a unicast at its gateway address
	// even when its hotspot firmware drops client subnet broadcasts.
	routes, _ := os.ReadFile("/proc/net/route")
	for _, line := range strings.Split(string(routes), "\n") {
		fields := strings.Fields(line)
		if len(fields) < 4 || fields[0] != address.Interface || fields[1] != "00000000" {
			continue
		}
		gateway, err := strconv.ParseUint(fields[2], 16, 32)
		if err == nil && gateway != 0 {
			hop := net.IPv4(byte(gateway), byte(gateway>>8), byte(gateway>>16), byte(gateway>>24))
			if address.network.Contains(hop) {
				targets = append(targets, hop)
			}
		}
	}
	return targets
}

func (g *lanGateway) advertise(ctx context.Context) {
	ticker := time.NewTicker(1500 * time.Millisecond)
	defer ticker.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
			g.mu.Lock()
			host := g.host
			active := g.invite != "" && time.Now().Before(g.expires)
			g.mu.Unlock()
			if active {
				g.sendBeacon(host)
			}
		}
	}
}

func (g *lanGateway) sendBeacon(host string) {
	for _, address := range lanAddresses() {
		if address.IP != host {
			continue
		}
		socket, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.ParseIP(host)})
		if err != nil {
			return
		}
		defer socket.Close()
		raw, err := socket.SyscallConn()
		if err == nil {
			_ = raw.Control(func(fd uintptr) {
				_ = syscall.SetsockoptInt(int(fd), syscall.SOL_SOCKET, syscall.SO_BROADCAST, 1)
			})
		}
		message, _ := json.Marshal(map[string]any{"ownlink": 1, "name": g.name, "host": host})
		for _, target := range gatewayTargets(address) {
			_, _ = socket.WriteToUDP(message, &net.UDPAddr{IP: target, Port: discoveryPort})
		}
		return
	}
}

func gatewayCertificate(state string) (tls.Certificate, string, error) {
	path := filepath.Join(state, "lan-identity.pem")
	identity, err := os.ReadFile(path)
	if errors.Is(err, os.ErrNotExist) {
		identity, err = createGatewayIdentity()
		if err != nil {
			return tls.Certificate{}, "", err
		}
		file, err := os.CreateTemp(state, ".identity-")
		if err != nil {
			return tls.Certificate{}, "", err
		}
		defer os.Remove(file.Name())
		_, writeErr := file.Write(identity)
		if err := errors.Join(writeErr, file.Sync(), file.Close()); err != nil {
			return tls.Certificate{}, "", err
		}
		err = os.Rename(file.Name(), path)
	}
	if err != nil {
		return tls.Certificate{}, "", err
	}
	certificate, err := tls.X509KeyPair(identity, identity)
	if err != nil || len(certificate.Certificate) == 0 {
		return tls.Certificate{}, "", fmt.Errorf("load local TLS identity: %w", err)
	}
	hash := sha256.Sum256(certificate.Certificate[0])
	return certificate, hex.EncodeToString(hash[:]), nil
}

func createGatewayIdentity() ([]byte, error) {
	private, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		return nil, err
	}
	serial, err := rand.Int(rand.Reader, new(big.Int).Lsh(big.NewInt(1), 127))
	if err != nil {
		return nil, err
	}
	serial.Add(serial, big.NewInt(1))
	now := time.Now()
	template := x509.Certificate{
		SerialNumber: serial, Subject: pkix.Name{CommonName: "OwnLink nearby gateway"},
		NotBefore: now.Add(-24 * time.Hour), NotAfter: now.AddDate(10, 0, 0),
		KeyUsage: x509.KeyUsageDigitalSignature, ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
	}
	der, err := x509.CreateCertificate(rand.Reader, &template, &template, &private.PublicKey, private)
	if err != nil {
		return nil, err
	}
	key, err := x509.MarshalPKCS8PrivateKey(private)
	if err != nil {
		return nil, err
	}
	certPEM := pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der})
	return append(certPEM, pem.EncodeToMemory(&pem.Block{Type: "PRIVATE KEY", Bytes: key})...), nil
}
