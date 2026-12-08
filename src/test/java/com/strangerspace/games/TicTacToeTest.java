package com.strangerspace.games;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class TicTacToeTest {

    @Test
    void detectsRowWin() {
        assertEquals("X", TicTacToe.outcome("XXX......"));
        assertEquals("O", TicTacToe.outcome("...OOO..."));
    }

    @Test
    void detectsDraw() {
        assertEquals("DRAW", TicTacToe.outcome("XOXOXOOXO"));
    }

    @Test
    void placeRejectsOccupied() {
        assertThrows(IllegalArgumentException.class, () -> TicTacToe.place("X........", 0, 'O'));
    }
}
