use std::f64::consts::PI;
use std::ops::{Add, Mul, MulAssign, Sub};
use std::sync::Arc;

#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct Complex32 {
    pub re: f32,
    pub im: f32,
}

impl Complex32 {
    #[inline(always)]
    pub fn new(re: f32, im: f32) -> Self {
        Self { re, im }
    }

    #[inline(always)]
    pub fn conj(self) -> Self {
        Self::new(self.re, -self.im)
    }

    #[inline(always)]
    pub fn norm_sqr(self) -> f32 {
        self.re * self.re + self.im * self.im
    }

    #[inline(always)]
    pub fn norm(self) -> f32 {
        self.re.hypot(self.im)
    }

    #[inline(always)]
    fn swapped(self) -> Self {
        Self::new(self.im, self.re)
    }

    fn unit(turns: f64) -> Self {
        let (s, c) = (turns * 2.0 * PI).sin_cos();
        Self::new(c as f32, s as f32)
    }
}

impl Add for Complex32 {
    type Output = Self;
    #[inline(always)]
    fn add(self, o: Self) -> Self {
        Self::new(self.re + o.re, self.im + o.im)
    }
}

impl Sub for Complex32 {
    type Output = Self;
    #[inline(always)]
    fn sub(self, o: Self) -> Self {
        Self::new(self.re - o.re, self.im - o.im)
    }
}

impl Mul for Complex32 {
    type Output = Self;
    #[inline(always)]
    fn mul(self, o: Self) -> Self {
        Self::new(self.re * o.re - self.im * o.im, self.re * o.im + self.im * o.re)
    }
}

impl Mul<f32> for Complex32 {
    type Output = Self;
    #[inline(always)]
    fn mul(self, k: f32) -> Self {
        Self::new(self.re * k, self.im * k)
    }
}

impl MulAssign for Complex32 {
    #[inline(always)]
    fn mul_assign(&mut self, o: Self) {
        *self = *self * o;
    }
}

impl MulAssign<f32> for Complex32 {
    #[inline(always)]
    fn mul_assign(&mut self, k: f32) {
        *self = *self * k;
    }
}

struct Plan {
    size: usize,
    stages: Vec<Vec<[Complex32; 3]>>,
    real: Vec<Complex32>,
}

impl Plan {
    fn new(size: usize) -> Self {
        assert!(size.is_power_of_two() && size >= 4);
        let mut stages = Vec::new();
        let mut n = size / 2;
        while n >= 4 {
            stages.push(
                (0..n / 4)
                    .map(|p| {
                        let t = -(p as f64) / n as f64;
                        [Complex32::unit(t), Complex32::unit(2.0 * t), Complex32::unit(3.0 * t)]
                    })
                    .collect(),
            );
            n /= 4;
        }
        let real = (0..=size / 4).map(|k| Complex32::unit(-(k as f64) / size as f64)).collect();
        Self { size, stages, real }
    }

    fn transform(&self, x: &mut [Complex32], y: &mut [Complex32]) -> bool {
        let mut stride = 1;
        let mut flipped = false;
        for twiddles in &self.stages {
            if flipped {
                radix4(y, x, twiddles, stride);
            } else {
                radix4(x, y, twiddles, stride);
            }
            flipped = !flipped;
            stride *= 4;
        }
        if stride < x.len() {
            if flipped {
                radix2(y, x);
            } else {
                radix2(x, y);
            }
            flipped = !flipped;
        }
        flipped
    }
}

fn radix4(x: &[Complex32], y: &mut [Complex32], twiddles: &[[Complex32; 3]], stride: usize) {
    let quarter = x.len() / 4;
    let (a, rest) = x.split_at(quarter);
    let (b, rest) = rest.split_at(quarter);
    let (c, d) = rest.split_at(quarter);
    let groups = a
        .chunks_exact(stride)
        .zip(b.chunks_exact(stride))
        .zip(c.chunks_exact(stride).zip(d.chunks_exact(stride)));
    for (([w1, w2, w3], ((a, b), (c, d))), out) in twiddles.iter().zip(groups).zip(y.chunks_exact_mut(4 * stride)) {
        let (o0, rest) = out.split_at_mut(stride);
        let (o1, rest) = rest.split_at_mut(stride);
        let (o2, o3) = rest.split_at_mut(stride);
        for q in 0..stride {
            let (a, b, c, d) = (a[q], b[q], c[q], d[q]);
            let (sum_ac, dif_ac, sum_bd, dif_bd) = (a + c, a - c, b + d, b - d);
            let turned = Complex32::new(-dif_bd.im, dif_bd.re);
            o0[q] = sum_ac + sum_bd;
            o1[q] = *w1 * (dif_ac - turned);
            o2[q] = *w2 * (sum_ac - sum_bd);
            o3[q] = *w3 * (dif_ac + turned);
        }
    }
}

fn radix2(x: &[Complex32], y: &mut [Complex32]) {
    let half = x.len() / 2;
    let (a, b) = x.split_at(half);
    let (lo, hi) = y.split_at_mut(half);
    for q in 0..half {
        lo[q] = a[q] + b[q];
        hi[q] = a[q] - b[q];
    }
}

pub struct RealToComplex(Plan);

impl RealToComplex {
    pub fn make_input_vec(&self) -> Vec<f32> {
        vec![0.0; self.0.size]
    }

    pub fn make_output_vec(&self) -> Vec<Complex32> {
        vec![Complex32::default(); self.0.size / 2 + 1]
    }

    pub fn make_scratch_vec(&self) -> Vec<Complex32> {
        vec![Complex32::default(); self.0.size / 2]
    }

    pub fn process(&self, input: &[f32], output: &mut [Complex32]) {
        self.process_with_scratch(input, output, &mut self.make_scratch_vec());
    }

    pub fn process_with_scratch(&self, input: &[f32], output: &mut [Complex32], scratch: &mut [Complex32]) {
        let half = self.0.size / 2;
        assert!(input.len() == 2 * half && output.len() == half + 1 && scratch.len() == half);
        for (z, x) in scratch.iter_mut().zip(input.chunks_exact(2)) {
            *z = Complex32::new(x[0], x[1]);
        }
        if !self.0.transform(scratch, &mut output[..half]) {
            output[..half].copy_from_slice(scratch);
        }
        let first = output[0];
        output[0] = Complex32::new(first.re + first.im, 0.0);
        output[half] = Complex32::new(first.re - first.im, 0.0);
        for k in 1..=half / 2 {
            let (a, b) = (output[k], output[half - k].conj());
            let even = (a + b) * 0.5;
            let odd = self.0.real[k] * (a - b) * 0.5;
            let turned = Complex32::new(odd.im, -odd.re);
            output[k] = even + turned;
            output[half - k] = (even - turned).conj();
        }
    }
}

pub struct ComplexToReal(Plan);

impl ComplexToReal {
    pub fn make_output_vec(&self) -> Vec<f32> {
        vec![0.0; self.0.size]
    }

    pub fn make_scratch_vec(&self) -> Vec<Complex32> {
        vec![Complex32::default(); self.0.size / 2]
    }

    pub fn process(&self, input: &mut [Complex32], output: &mut [f32]) {
        self.process_with_scratch(input, output, &mut self.make_scratch_vec());
    }

    pub fn process_with_scratch(&self, input: &mut [Complex32], output: &mut [f32], scratch: &mut [Complex32]) {
        let half = self.0.size / 2;
        assert!(output.len() == 2 * half && input.len() == half + 1 && scratch.len() == half);
        let (low, high) = (input[0].re, input[half].re);
        scratch[0] = Complex32::new(low + high, low - high).swapped();
        for k in 1..=half / 2 {
            let (a, b) = (input[k], input[half - k].conj());
            let even = a + b;
            let odd = self.0.real[k].conj() * (a - b);
            let turned = Complex32::new(-odd.im, odd.re);
            scratch[k] = (even + turned).swapped();
            scratch[half - k] = (even - turned).conj().swapped();
        }
        let done = if self.0.transform(scratch, &mut input[..half]) { &input[..half] } else { &scratch[..] };
        for (z, x) in done.iter().zip(output.chunks_exact_mut(2)) {
            x[0] = z.im;
            x[1] = z.re;
        }
    }
}

pub fn forward(size: usize) -> Arc<RealToComplex> {
    Arc::new(RealToComplex(Plan::new(size)))
}

pub fn inverse(size: usize) -> Arc<ComplexToReal> {
    Arc::new(ComplexToReal(Plan::new(size)))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::automix::util::XorShift;

    fn noise(n: usize) -> Vec<f32> {
        let mut rng = XorShift(n as u64 + 7);
        (0..n).map(|_| rng.next_f32()).collect()
    }

    #[test]
    fn matches_a_direct_transform() {
        for n in [4usize, 8, 16, 32, 64, 256, 512] {
            let x = noise(n);
            let plan = forward(n);
            let mut out = plan.make_output_vec();
            plan.process(&x, &mut out);
            for (k, got) in out.iter().enumerate() {
                let (mut re, mut im) = (0.0f64, 0.0f64);
                for (i, v) in x.iter().enumerate() {
                    let t = -2.0 * PI * (i * k % n) as f64 / n as f64;
                    re += *v as f64 * t.cos();
                    im += *v as f64 * t.sin();
                }
                assert!((got.re as f64 - re).abs() < 1e-3 && (got.im as f64 - im).abs() < 1e-3, "{n} {k}");
            }
        }
    }

    #[test]
    fn inverse_restores_the_input_scaled_by_size() {
        for n in [4usize, 8, 1024, 2048, 4096, 8192] {
            let x = noise(n);
            let mut spec = forward(n).make_output_vec();
            forward(n).process(&x, &mut spec);
            let mut back = vec![0.0; n];
            inverse(n).process(&mut spec, &mut back);
            for (a, b) in x.iter().zip(&back) {
                assert!((a - b / n as f32).abs() < 1e-5, "{n}");
            }
        }
    }
}
