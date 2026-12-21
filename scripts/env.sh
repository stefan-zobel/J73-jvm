# Source this file to build with JDK 25:  . scripts/env.sh
# The JDK is the one in J73_JDK, or else the one in JAVA_HOME.
if [ -z "$J73_JDK" ]; then
  if [ -n "$JAVA_HOME" ]; then J73_JDK="$JAVA_HOME"
  elif [ -d "/usr/lib/jvm/java-25-openjdk-amd64" ]; then J73_JDK="/usr/lib/jvm/java-25-openjdk-amd64"
  fi
fi
j73_major=$(sed -n 's/^JAVA_VERSION="\([0-9]*\).*/\1/p' "$J73_JDK/release" 2>/dev/null)
if [ -z "$j73_major" ] || [ "$j73_major" -lt 25 ]; then
  echo "env.sh: '$J73_JDK' is not a JDK 25 or later; set J73_JDK to one" >&2
  unset j73_major
  return 1 2>/dev/null || exit 1
fi
unset j73_major
export J73_JDK
export JAVA_HOME="$J73_JDK"
if command -v cygpath >/dev/null 2>&1; then PATH="$(cygpath -u "$JAVA_HOME")/bin:$PATH"
else PATH="$JAVA_HOME/bin:$PATH"
fi
export PATH
