package com.strangerspace.games;

final class TicTacToe {

    private static final int[][] LINES = {
            {0, 1, 2}, {3, 4, 5}, {6, 7, 8},
            {0, 3, 6}, {1, 4, 7}, {2, 5, 8},
            {0, 4, 8}, {2, 4, 6}
    };

    private TicTacToe() {
    }

    static String emptyBoard() {
        return ".........";
    }

    /** Returns X, O, DRAW, or empty string if still in progress. */
    static String outcome(String board) {
        for (int[] line : LINES) {
            char a = board.charAt(line[0]);
            if (a == '.') {
                continue;
            }
            if (a == board.charAt(line[1]) && a == board.charAt(line[2])) {
                return String.valueOf(a);
            }
        }
        if (board.indexOf('.') < 0) {
            return "DRAW";
        }
        return "";
    }

    static String place(String board, int cell, char mark) {
        if (cell < 0 || cell > 8) {
            throw new IllegalArgumentException("cell");
        }
        if (board.charAt(cell) != '.') {
            throw new IllegalArgumentException("occupied");
        }
        return board.substring(0, cell) + mark + board.substring(cell + 1);
    }
}
