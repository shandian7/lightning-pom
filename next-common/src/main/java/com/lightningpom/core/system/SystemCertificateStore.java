package com.lightningpom.core.system;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Platform-level certificate rows; no tenant column, because a certificate is installation-wide. */
public interface SystemCertificateStore {

    List<SystemCertificate> list();

    Optional<SystemCertificate> find(UUID id);

    void create(SystemCertificate certificate);

    void delete(UUID id);
}
