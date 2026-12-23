package com.lightningpom.asset.controlplane.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.lightningpom.asset.core.usecase.CreateAssetUseCase;
import com.lightningpom.asset.core.usecase.DeleteAssetWithTerminalsUseCase;
import com.lightningpom.asset.core.usecase.GetAssetUseCase;
import com.lightningpom.asset.core.usecase.IssueTerminalTicketUseCase;
import com.lightningpom.asset.core.usecase.ProbeAssetUseCase;
import com.lightningpom.asset.core.usecase.ResetAssetHostKeyUseCase;
import com.lightningpom.asset.core.usecase.UpdateAssetUseCase;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.usecase.ListAssetsUseCase;
import java.time.Clock;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The delete route asks one use case to do the whole delete.
 *
 * <p>The route used to remove the row and then close the terminal sessions itself, which meant it held the
 * terminal port and could have closed somebody else's shell on a refused delete. The close belongs to the use
 * case, next to the authorization that refuses the delete in the first place; what is left for the route is
 * to ask, with the caller's own id.
 */
class AssetControllerDeleteTest {

    private static final Principal OWNER = new Principal("u-owner", TenantId.STANDALONE, Set.of(Role.OWNER));
    private static final UUID ASSET = UUID.randomUUID();

    private final DeleteAssetWithTerminalsUseCase deleteAsset = mock(DeleteAssetWithTerminalsUseCase.class);
    private final AssetController controller = new AssetController(
            mock(CreateAssetUseCase.class),
            mock(UpdateAssetUseCase.class),
            deleteAsset,
            mock(ListAssetsUseCase.class),
            mock(GetAssetUseCase.class),
            mock(ProbeAssetUseCase.class),
            mock(ResetAssetHostKeyUseCase.class),
            mock(IssueTerminalTicketUseCase.class),
            30,
            Clock.systemUTC());

    @Test
    void theRouteAsksTheUseCaseThatDeletesTheRowAndClosesTheSessions() {
        controller.delete(OWNER, ASSET);

        verify(deleteAsset).delete(eq(OWNER), eq(ASSET), any(Instant.class));
    }
}
