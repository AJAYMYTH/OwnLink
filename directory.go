package main

import (
	"encoding/json"
	"errors"
	"net/http"
	"os"
	"path/filepath"
	"sync"
)

type phoneEntry struct {
	Name   string `json:"name"`
	Number string `json:"number"`
	Kind   string `json:"kind,omitempty"`
	Time   int64  `json:"time,omitempty"`
}

type phoneDirectory struct {
	Contacts []phoneEntry `json:"contacts"`
	Recent   []phoneEntry `json:"recent"`
	Imported bool         `json:"imported,omitempty"`
}

type directoryStore struct {
	mu   sync.Mutex
	path string
	data phoneDirectory
}

func (s *directoryStore) load() error {
	raw, err := os.ReadFile(s.path)
	if errors.Is(err, os.ErrNotExist) {
		return nil
	}
	if err != nil {
		return err
	}
	var data phoneDirectory
	if err := json.Unmarshal(raw, &data); err != nil {
		return err
	}
	s.data = data
	return nil
}

func (s *directoryStore) snapshot() phoneDirectory {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.data
}

func (s *directoryStore) replace(data phoneDirectory) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	if !data.Imported {
		if err := os.Remove(s.path); err != nil && !errors.Is(err, os.ErrNotExist) {
			return err
		}
	} else {
		file, err := os.CreateTemp(filepath.Dir(s.path), ".directory-")
		if err != nil {
			return err
		}
		defer os.Remove(file.Name())
		writeErr := json.NewEncoder(file).Encode(data)
		if err := errors.Join(writeErr, file.Sync(), file.Close()); err != nil {
			return err
		}
		if err := os.Rename(file.Name(), s.path); err != nil {
			return err
		}
	}
	s.data = data
	return nil
}

func (a *app) receiveDirectory(w http.ResponseWriter, r *http.Request) {
	var data phoneDirectory
	if err := readJSON(w, r, 512<<10, &data); err != nil || len(data.Contacts) > 2000 || len(data.Recent) > 100 {
		http.Error(w, "Invalid contacts or call history.", http.StatusBadRequest)
		return
	}
	for _, list := range [][]phoneEntry{data.Contacts, data.Recent} {
		for _, item := range list {
			if len(item.Name) > 512 || len(item.Number) > 512 || len(item.Kind) > 40 {
				http.Error(w, "Invalid contact or call history entry.", http.StatusBadRequest)
				return
			}
		}
	}
	data.Imported = true
	if err := a.directory.replace(data); err != nil {
		http.Error(w, "Could not save the phone directory on Fedora.", http.StatusInternalServerError)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (a *app) desktopDirectory(w http.ResponseWriter, _ *http.Request) {
	writeJSON(w, http.StatusOK, a.directory.snapshot())
}

func (a *app) clearDirectory(w http.ResponseWriter, _ *http.Request) {
	if err := a.directory.replace(phoneDirectory{}); err != nil {
		http.Error(w, "Could not clear the phone directory on Fedora.", http.StatusInternalServerError)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}
