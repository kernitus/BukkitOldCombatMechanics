/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.module;

import kernitus.plugin.OldCombatMechanics.OCMMain;

/**
 * A module to hide particles from sweep attacks.
 */
public class ModuleSwordSweepParticles extends OCMModule {

    private final Object particleListener;

    public ModuleSwordSweepParticles(OCMMain plugin) {
        super(plugin, "disable-sword-sweep-particles");
        particleListener = plugin.getPacketSupport().sweepListener(
                this::isEnabled,
                player -> debug("Cancelled sweep particles", player)
        );
        reload();
    }

    @Override
    public void reload() {
        onListenerStateChanged(needsListener());
    }

    @Override
    public void onListenerStateChanged(boolean enabled) {
        plugin.getPacketSupport().update("sweep particle suppression", particleListener, enabled);
    }
}
