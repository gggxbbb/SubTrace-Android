package backupage

import (
	"bytes"
	"io"
	"os"
	"path/filepath"
	"testing"

	"filippo.io/age"
)

func TestBackupInteroperability(t *testing.T) {
	if err := os.MkdirAll("build", 0700); err != nil {
		t.Fatal(err)
	}
	directory, err := os.MkdirTemp("build", "age-test-")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { os.RemoveAll(directory) })
	plain := bytes.Repeat([]byte("{\"event\":\"backup\"}\n"), 12000)
	const password = "consistent test passphrase 2026"
	source := filepath.Join(directory, "input.jsonl")
	encrypted := filepath.Join(directory, "input.jsonl.age")
	if err := os.WriteFile(source, plain, 0600); err != nil {
		t.Fatal(err)
	}
	if err := EncryptFile(source, encrypted, password, int64(len(plain))); err != nil {
		t.Fatal(err)
	}
	// Verify the produced file with the reference age API directly.
	file, err := os.Open(encrypted)
	if err != nil {
		t.Fatal(err)
	}
	identity, err := age.NewScryptIdentity(password)
	if err != nil {
		t.Fatal(err)
	}
	reader, err := age.Decrypt(file, identity)
	if err != nil {
		t.Fatal(err)
	}
	decoded, err := io.ReadAll(reader)
	file.Close()
	if err != nil || !bytes.Equal(decoded, plain) {
		t.Fatalf("reference decryption failed: %v", err)
	}
	output := filepath.Join(directory, "restored.jsonl")
	if err := DecryptFile(encrypted, output, password, int64(len(plain))); err != nil {
		t.Fatal(err)
	}
	decoded, err = os.ReadFile(output)
	if err != nil || !bytes.Equal(decoded, plain) {
		t.Fatalf("restored file mismatch: %v", err)
	}
	failure := filepath.Join(directory, "invalid.jsonl")
	if err := DecryptFile(encrypted, failure, "wrong passphrase", int64(len(plain))); err == nil {
		t.Fatal("accepted incorrect passphrase")
	}
	if _, err := os.Stat(failure); !os.IsNotExist(err) {
		t.Fatal("incomplete file was retained")
	}
	if err := DecryptFile(encrypted, failure, password, int64(len(plain)-1)); err == nil {
		t.Fatal("accepted oversized plaintext")
	}
	if _, err := os.Stat(failure); !os.IsNotExist(err) {
		t.Fatal("oversized file was retained")
	}
	if err := EncryptFile(source, encrypted, password, int64(len(plain))); err == nil {
		t.Fatal("overwrote an existing encrypted backup")
	}
}
