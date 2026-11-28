tasks.register("run") {
    group = "application"
    description = "Runs the Vanguard Strata Compose Desktop Supervisor Command Center."
    dependsOn(":strata-terminal-client:composeApp:run")
}
