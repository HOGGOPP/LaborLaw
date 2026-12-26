<template>
  <svg class="legal-engraving" viewBox="0 0 310 160" fill="none" stroke-linejoin="round"
       stroke-linecap="round" aria-hidden="true" xmlns="http://www.w3.org/2000/svg">
    <defs>
      <pattern id="hatching" width="3" height="3" patternUnits="userSpaceOnUse">
        <path d="M0 3 3 0" stroke="currentColor" stroke-width=".65" />
      </pattern>
      <g id="scale-pan">
        <circle cx="0" cy="0" r="2"/>
        <path d="M0 2 -22 55M0 2 22 55M0 2V55" stroke-width=".85"/>
        <path d="M-23 55Q0 76 23 55ZM-24 55H24M-19 58H19" fill="url(#hatching)"/>
      </g>
      <g id="bound-volume">
        <path d="M4 0H101L119 6 115 8V18L119 19 20 22 4 15C-2 13-2 2 4 0Z" fill="var(--paper)"/>
        <path d="M21 7 118 6M20 20 116 17M22 9 113 8M22 17 113 15M25 14 94 12" stroke-width=".75"/>
        <path d="M5 0 22 7Q17 14 21 22L4 15C-2 13-2 2 5 0Z" fill="url(#hatching)"/>
        <path d="M8 2Q3 7 8 16M17 5Q12 10 17 20M10 3Q5 8 10 17" />
      </g>
      <path id="leaf" d="M0 0Q-5-13-1-25 6-10 0 0Z" fill="url(#hatching)" stroke-width=".85"/>
    </defs>
    <g stroke="currentColor" stroke-width="1.3">
      <path d="M9 149H292M40 153H136M150 153H249M297 149H306M75 157H108" opacity=".45"/>
      <g transform="translate(138,0)">
        <path d="M-2 34 -4 119 -9 129H9L4 119 2 34M0 39V119" fill="url(#hatching)"/>
        <path d="M-5 37H5M-6 40H6M-6 114H6M-6 118H6M-10 128H10L14 134H-14Z"/>
        <path d="M-14 134 -26 140V144H26V140L14 134ZM-26 140H26M-30 144H30V148H-30Z" fill="url(#hatching)"/>
        <path d="M-2 24V18Q-7 13 0 4 7 13 2 18V24M-4 19H4" fill="var(--gold)"/>
        <path d="M-61 38Q-64 30-56 32C-39 36-20 25 0 24Q26 24 55 32Q65 31 61 38M-58 36C-31 42-26 28 0 29Q18 28 58 36"/>
        <circle cy="28" r="7" fill="var(--paper)"/><circle cy="28" r="3" fill="var(--gold)"/>
        <use href="#scale-pan" x="-60" y="39"/><use href="#scale-pan" x="60" y="39"/>
      </g>
      <g stroke="var(--brass)" opacity=".8">
        <path d="M228 137Q267 111 279 50M60 145Q37 137 22 106"/>
        <use href="#leaf" transform="translate(277 57) rotate(15)"/>
        <use href="#leaf" transform="translate(271 76) rotate(-17)"/>
        <use href="#leaf" transform="translate(270 80) rotate(55)"/>
        <use href="#leaf" transform="translate(263 94) rotate(-20)"/>
        <use href="#leaf" transform="translate(261 99) rotate(62)"/>
        <use href="#leaf" transform="translate(251 115) rotate(72)"/>
        <use href="#leaf" transform="translate(249 114) rotate(-21)"/>
        <use href="#leaf" transform="translate(32 124) rotate(-35)"/>
        <use href="#leaf" transform="translate(39 132) rotate(-5)"/>
        <use href="#leaf" transform="translate(50 140) rotate(-73)"/>
      </g>
      <use href="#bound-volume" transform="translate(154 126)"/>
      <use href="#bound-volume" transform="translate(164 108) scale(.85 .86)"/>
      <path d="M186 118 186 135 191 131 196 135V118Z" fill="var(--gold)" stroke="var(--brass)"/>
      <g transform="translate(49 126)">
        <path d="M0 7Q20-5 42 7Q56-3 82 4L79 16 42 22 0 20Z" fill="var(--paper)"/>
        <path d="M-3 21 42 23 83 17M3 13 40 19 78 11M3 17 40 21 78 14" stroke-width=".9"/>
        <path d="M42 19V7M3 9Q24 3 42 19Q59 6 78 7" fill="url(#hatching)"/>
      </g>
    </g>
  </svg>
</template>
