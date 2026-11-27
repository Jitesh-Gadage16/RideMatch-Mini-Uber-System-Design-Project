#!/bin/bash
# Creates the RideMatch topics. Safe to re-run (--if-not-exists).
set -e
BOOTSTRAP=kafka:29092
KT=/opt/kafka/bin/kafka-topics.sh

create() {
  local name=$1 partitions=$2
  $KT --bootstrap-server "$BOOTSTRAP" --create --if-not-exists \
      --topic "$name" --partitions "$partitions" --replication-factor 1
}

# key = driverId -> each driver's pings stay in order
create driver-location 12
# key = riderId
create ride-requests 6
# key = tripId -> all events for one trip stay in order
create trip-events 6
# key = geohash5 zone
create surge-updates 3

echo "Topics:"
$KT --bootstrap-server "$BOOTSTRAP" --list
