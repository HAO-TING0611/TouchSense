#pragma once
// Onboard LED shows the link to the phone:
//                          RGB (DevKitC)     single color (XIAO Sense)
//   waiting for the phone  blinking blue     fast blink
//   BLE, no hotspot yet    blinking green    slow blink
//   BLE + hotspot          solid green       solid
#include <Arduino.h>

void statusLedBegin();
void statusLedUpdate(bool bleConnected, bool wifiConnected);   // call often from loop()
