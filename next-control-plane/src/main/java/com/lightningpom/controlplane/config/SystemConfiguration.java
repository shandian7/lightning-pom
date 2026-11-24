package com.lightningpom.controlplane.config;

import com.lightningpom.controlplane.application.S3ObjectStore;
import com.lightningpom.controlplane.application.SystemBackupService;
import com.lightningpom.controlplane.application.SystemCertificateService;
import com.lightningpom.controlplane.application.SystemSettingsService;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.system.PlatformDatabase;
import com.lightningpom.core.system.SystemBackupKey;
import com.lightningpom.core.system.SystemBackupObjectStore;
import com.lightningpom.core.system.SystemBackupStore;
import com.lightningpom.core.system.SystemCertificateKey;
import com.lightningpom.core.system.SystemCertificateStore;
import com.lightningpom.core.system.SystemSettingsStore;
import java.net.URI;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The platform backup's key and storage directory, both deployment configuration rather than rows. */
@Configuration(proxyBeanMethods = false)
public class SystemConfiguration {

    @Bean
    SystemCertificateService systemCertificateService(
            SystemCertificateStore store,
            @Value("${lightningpom.system.certificate-key:}") String key,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        return new SystemCertificateService(store, SystemCertificateKey.fromBase64(key), audit, unitOfWork);
    }

    @Bean
    SystemSettingsService systemSettingsService(
            SystemSettingsStore settings, PlatformDatabase database, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new SystemSettingsService(settings, database, audit, unitOfWork);
    }

    @Bean
    SystemBackupService systemBackupService(
            PlatformDatabase database,
            SystemBackupStore store,
            @Value("${lightningpom.system.backup-key:}") String key,
            @Value("${lightningpom.system.backup-dir:backups}") String directory,
            @Value("${lightningpom.system.backup.s3.endpoint:}") String s3Endpoint,
            @Value("${lightningpom.system.backup.s3.bucket:}") String s3Bucket,
            @Value("${lightningpom.system.backup.s3.region:us-east-1}") String s3Region,
            @Value("${lightningpom.system.backup.s3.access-key:}") String s3AccessKey,
            @Value("${lightningpom.system.backup.s3.secret-key:}") String s3SecretKey,
            @Value("${lightningpom.system.backup.s3.prefix:}") String s3Prefix,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        SystemBackupObjectStore objects =
                s3Endpoint.isBlank() || s3Bucket.isBlank() || s3AccessKey.isBlank() || s3SecretKey.isBlank()
                        ? null
                        : new S3ObjectStore(
                                URI.create(s3Endpoint), s3Bucket, s3Region, s3AccessKey, s3SecretKey, s3Prefix);
        return new SystemBackupService(
                database, store, SystemBackupKey.fromBase64(key), Path.of(directory), objects, audit, unitOfWork);
    }
}
