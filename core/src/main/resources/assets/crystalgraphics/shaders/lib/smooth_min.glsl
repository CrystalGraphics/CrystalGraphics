#pragma once

// The smaller of a and b, with a circular turn where they are within radius of each other, instead of a crease: a
// distance taken from two straight edges then follows a round corner, however far from them it is read. radius 0 is
// min(a, b). Inigo Quilez's circular smooth minimum.
float smooth_min_circular(float a, float b, float radius) {
    float gap = a - b;
    if (abs(gap) >= radius) return min(a, b);
    return (a + b + sqrt(2.0 * radius * radius - gap * gap)) * 0.5 - radius;
}
