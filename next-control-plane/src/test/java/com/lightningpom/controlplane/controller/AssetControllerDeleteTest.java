package com.lightningpom.controlplane.controller;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.terminal.TerminalSessionCloser;
import com.lightningpom.core.usecase.CreateAssetUseCase;
import com.lightningpom.core.usecase.DeleteAssetUseCase;
import com.lightningpom.core.usecase.GetAssetUseCase;
import com.lightningpom.core.usecase.IssueTerminalTicketUseCase;
import com.lightningpom.core.usecase.ListAssetsUseCase;
import com.lightningpom.core.usecase.ProbeAssetUseCase;
import com.lightningpom.core.usecase.ResetAssetHostKeyUseCase;
import com.lightningpom.core.usecase.UpdateAssetUseCase;
import java.time.Clock;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

/**
 * The delete route's second half: the sessions this instance holds for the asset are closed only after
 * the use case accepted the delete, so a refused caller cannot tear down somebody else's shell.
 */
class AssetControllerDeleteTest {

    private static final Principal OWNER = new Principal("u-owner", TenantId.STANDALONE, Set.of(Role.OWNER));
    private static final UUID ASSET = UUID.randomUUID();

    private final DeleteAssetUseCase deleteAsset = mock(DeleteAssetUseCase.class);
    private final TerminalSessionCloser sessions = mock(TerminalSessionCloser.class);
    private final AssetController controller = new AssetController(
            mock(CreateAssetUseCase.class),
            mock(UpdateAssetUseCase.class),
            deleteAsset,
            mock(ListAssetsUseCase.class),
            mock(GetAssetUseCase.class),
            mock(ProbeAssetUseCase.class),
            mock(ResetAssetHostKeyUseCase.class),
            mock(IssueTerminalTicketUseCase.class),
            sessions,
            30,
            Clock.systemUTC());

    @Test
    void aDeletedAssetClosesItsSessionsAfterTheUseCaseAcceptedIt() {
        controller.delete(OWNER, ASSET);

        InOrder order = inOrder(deleteAsset, sessions);
        order.verify(deleteAsset).delete(eq(OWNER), eq(ASSET), any(Instant.class));
        order.verify(sessions).closeAll(TenantId.STANDALONE, ASSET, "assetDeleted");
    }

    @Test
    void aRefusedDeleteLeavesTheSessionsAlone() {
        doThrow(new AuthorizationException("principal may not MANAGE_ASSETS"))
                .when(deleteAsset)
                .delete(eq(OWNER), eq(ASSET), any(Instant.class));

        assertThrows(AuthorizationException.class, () -> controller.delete(OWNER, ASSET));
        verifyNoInteractions(sessions);
    }
}
