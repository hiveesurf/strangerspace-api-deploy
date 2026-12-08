package com.strangerspace.admin;

import java.io.PrintStream;
import java.util.Map;

public final class AdminCliAccess {

    private final AdminCli cli;

    public AdminCliAccess(Map<String, String> env, PrintStream out) {
        this.cli = new AdminCli(env, out);
    }

    public void create(String username) throws Exception {
        try {
            cli.run(new String[] {"create", username, "--no-mfa"});
        } catch (AdminCli.CliError error) {
            if (!error.getMessage().contains("already exists")) {
                throw error;
            }
        }
    }

    public int run(String... args) throws Exception {
        return cli.run(args);
    }
}
