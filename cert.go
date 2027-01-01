package main

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/base64"
	"encoding/pem"
	"errors"
	"math/big"
	"net"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

// certStore issues one self-signed certificate per local address and keeps it
// on disk, so a phone that accepted it once is not asked again. They all share
// one key, whose fingerprint is in the QR code: the app trusts only that.
type certStore struct {
	dir string
	key *ecdsa.PrivateKey
	pin string
	mu  sync.Mutex
	got map[string]*tls.Certificate
}

func openCerts(dir string) (*certStore, error) {
	c := &certStore{dir: dir, got: map[string]*tls.Certificate{}}
	file := filepath.Join(dir, "key.pem")
	if b, err := os.ReadFile(file); err == nil {
		if p, _ := pem.Decode(b); p != nil {
			if k, err := x509.ParsePKCS8PrivateKey(p.Bytes); err == nil {
				c.key, _ = k.(*ecdsa.PrivateKey)
			}
		}
	}
	if c.key == nil {
		k, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
		if err != nil {
			return nil, err
		}
		c.key = k
		b, err := encodeKey(k)
		if err != nil {
			return nil, err
		}
		if err := os.WriteFile(file, b, 0o600); err != nil {
			return nil, err
		}
	}
	pub, err := x509.MarshalPKIXPublicKey(&c.key.PublicKey)
	if err != nil {
		return nil, err
	}
	sum := sha256.Sum256(pub)
	c.pin = base64.RawURLEncoding.EncodeToString(sum[:16]) // 128 bits are plenty, and a short code is easier to scan
	return c, nil
}

func encodeKey(k *ecdsa.PrivateKey) ([]byte, error) {
	b, err := x509.MarshalPKCS8PrivateKey(k)
	return pem.EncodeToMemory(&pem.Block{Type: "PRIVATE KEY", Bytes: b}), err
}

func (c *certStore) get(hello *tls.ClientHelloInfo) (*tls.Certificate, error) {
	host, _, err := net.SplitHostPort(hello.Conn.LocalAddr().String())
	if err != nil {
		return nil, err
	}
	ip := net.ParseIP(host)
	if ip == nil {
		return nil, errors.New("no local address")
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	key := ip.String()
	if crt := c.got[key]; crt != nil && time.Now().Before(crt.Leaf.NotAfter) {
		return crt, nil
	}
	file := filepath.Join(c.dir, "cert-"+strings.ReplaceAll(key, ":", "_")+".pem")
	if crt, err := tls.LoadX509KeyPair(file, file); err == nil && crt.Leaf != nil && time.Now().Before(crt.Leaf.NotAfter) && c.key.PublicKey.Equal(crt.Leaf.PublicKey) {
		c.got[key] = &crt
		return &crt, nil
	}
	pemData, err := selfSigned(ip, c.key)
	if err != nil {
		return nil, err
	}
	os.WriteFile(file, pemData, 0o600)
	crt, err := tls.X509KeyPair(pemData, pemData)
	if err != nil {
		return nil, err
	}
	c.got[key] = &crt
	return &crt, nil
}

func selfSigned(ip net.IP, key *ecdsa.PrivateKey) ([]byte, error) {
	serial, err := rand.Int(rand.Reader, new(big.Int).Lsh(big.NewInt(1), 120))
	if err != nil {
		return nil, err
	}
	t := &x509.Certificate{
		SerialNumber: serial,
		Subject:      pkix.Name{CommonName: "PhoneCam"},
		NotBefore:    time.Now().Add(-24 * time.Hour),
		NotAfter:     time.Now().Add(390 * 24 * time.Hour),
		KeyUsage:     x509.KeyUsageDigitalSignature,
		ExtKeyUsage:  []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
		IPAddresses:  []net.IP{ip},
	}
	der, err := x509.CreateCertificate(rand.Reader, t, t, &key.PublicKey, key)
	if err != nil {
		return nil, err
	}
	kder, err := encodeKey(key)
	if err != nil {
		return nil, err
	}
	out := pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der})
	return append(out, kder...), nil
}
