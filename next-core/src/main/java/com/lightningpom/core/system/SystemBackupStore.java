package com.lightningpom.core.system;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Platform-level backup rows; there is deliberately no tenant column. */
public interface SystemBackupStore {

    List<SystemBackup> list();

    Optional<SystemBackup> find(UUID id);

    void create(SystemBackup backup);

    void updateStatus(UUID id, SystemBackup.Status status);

    void delete(UUID id);
}
