package com.lightningpom.platform.infra.jdbc.tx;

import com.lightningpom.core.port.UnitOfWork;
import java.util.function.Supplier;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@link UnitOfWork} on a Spring transaction manager. The use cases decide what is atomic; this
 * class only supplies the mechanism, so a use case never has to remember an annotation.
 *
 * <p>Retries for lost constraint races belong to {@link RetryingUnitOfWork}, which wraps this: a
 * rolled-back transaction cannot be resumed from inside it.
 */
public final class SpringUnitOfWork implements UnitOfWork {

    private final TransactionTemplate template;

    public SpringUnitOfWork(PlatformTransactionManager transactionManager) {
        this.template = new TransactionTemplate(transactionManager);
    }

    @Override
    public <T> T run(Supplier<T> work) {
        return template.execute(status -> work.get());
    }
}
