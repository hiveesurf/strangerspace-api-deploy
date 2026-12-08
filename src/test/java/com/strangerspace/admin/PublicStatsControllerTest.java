package com.strangerspace.admin;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PublicStatsControllerTest {

    @Test
    void roundsUpToTheNextFriendlyStep() {
        assertThat(PublicStatsController.roundUp(0)).isZero();
        assertThat(PublicStatsController.roundUp(1)).isEqualTo(10);
        assertThat(PublicStatsController.roundUp(7)).isEqualTo(10);
        assertThat(PublicStatsController.roundUp(10)).isEqualTo(10);
        assertThat(PublicStatsController.roundUp(11)).isEqualTo(20);
        assertThat(PublicStatsController.roundUp(37)).isEqualTo(50);
        assertThat(PublicStatsController.roundUp(120)).isEqualTo(200);
        assertThat(PublicStatsController.roundUp(899)).isEqualTo(1000);
        assertThat(PublicStatsController.roundUp(1001)).isEqualTo(2000);
    }
}
