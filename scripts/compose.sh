# Sourced by the scripts that use Docker Compose. Defines `compose`, which runs Compose however this
# machine has it: as Docker's plugin, `docker compose`, or as a command of its own, `docker-compose`,
# which is how Homebrew installs it on a Mac. Without the plugin, `docker compose up -d` fails with
# "unknown shorthand flag: 'd'", since Docker doesn't know `compose` and takes -d as its own option.

if docker compose version > /dev/null 2>&1; then
  COMPOSE="docker compose"
elif command -v docker-compose > /dev/null 2>&1; then
  COMPOSE="docker-compose"
else
  echo "Docker Compose isn't installed. Install Docker Desktop, or Compose with your package manager." >&2
  exit 1
fi

compose() {
  # Unquoted, so "docker compose" is two words
  $COMPOSE "$@"
}
