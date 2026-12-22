package backupage

import (
	"errors"
	"io"
	"os"

	"filippo.io/age"
)

const workFactor = 18

func EncryptFile(sourcePath, targetPath, passphrase string, maxPlainBytes int64) error {
	recipient, err := age.NewScryptRecipient(passphrase)
	if err != nil {
		return err
	}
	recipient.SetWorkFactor(workFactor)
	return transformFile(sourcePath, targetPath, func(source io.Reader, target io.Writer) error {
		writer, err := age.Encrypt(target, recipient)
		if err != nil {
			return err
		}
		if err := copyBounded(writer, source, maxPlainBytes); err != nil {
			return err
		}
		return writer.Close()
	})
}

func DecryptFile(sourcePath, targetPath, passphrase string, maxPlainBytes int64) error {
	identity, err := age.NewScryptIdentity(passphrase)
	if err != nil {
		return err
	}
	identity.SetMaxWorkFactor(workFactor)
	return transformFile(sourcePath, targetPath, func(source io.Reader, target io.Writer) error {
		reader, err := age.Decrypt(source, identity)
		if err != nil {
			return err
		}
		return copyBounded(target, reader, maxPlainBytes)
	})
}

func copyBounded(target io.Writer, source io.Reader, limit int64) error {
	if limit <= 0 || limit == 1<<63-1 {
		return errors.New("invalid backup size limit")
	}
	written, err := io.Copy(target, io.LimitReader(source, limit+1))
	if err != nil {
		return err
	}
	if written > limit {
		return errors.New("backup exceeds size limit")
	}
	return nil
}

func transformFile(sourcePath, targetPath string, transform func(io.Reader, io.Writer) error) error {
	source, err := os.Open(sourcePath)
	if err != nil {
		return err
	}
	defer source.Close()
	target, err := os.OpenFile(targetPath, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0600)
	if err != nil {
		return err
	}
	complete := false
	defer func() {
		if !complete {
			target.Close()
			os.Remove(targetPath)
		}
	}()
	if err := transform(source, target); err != nil {
		return err
	}
	if err := target.Sync(); err != nil {
		return err
	}
	if err := target.Close(); err != nil {
		return err
	}
	complete = true
	return nil
}
